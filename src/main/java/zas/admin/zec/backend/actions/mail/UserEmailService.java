package zas.admin.zec.backend.actions.mail;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import zas.admin.zec.backend.config.properties.ZiaMailProperties;
import zas.admin.zec.backend.persistence.entity.EmailVerificationEntity;
import zas.admin.zec.backend.persistence.entity.UserEntity;
import zas.admin.zec.backend.persistence.repository.EmailVerificationRepository;
import zas.admin.zec.backend.persistence.repository.UserRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

/**
 * Adresse mail de l'utilisateur (F25a) : validée par un code à 6 chiffres envoyé à cette adresse, elle sert ensuite
 * d'expéditeur aux mails envoyés depuis ZIA. Changer d'adresse retire l'adresse validée jusqu'à la nouvelle validation.
 */
@Slf4j
@Service
public class UserEmailService {

    /**
     * État de l'adresse de l'utilisateur.
     *
     * @param email    adresse validée, adresse en cours de validation ou suggestion ({@code prénom.nom@domaine})
     * @param verified l'adresse est validée
     * @param pending  un code encore valable a été envoyé à l'adresse
     */
    public record EmailStatus(String email, boolean verified, boolean pending) {}

    /** Longueur maximale d'une adresse (colonnes {@code VARCHAR(320)}). */
    private static final int MAX_EMAIL_LENGTH = 320;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String SUBJECT = "ZIA : code de validation / Bestätigungscode / codice di conferma";
    private static final String BODY = """
            Votre code de validation ZIA : %1$s (valable %2$d minutes).
            Ihr ZIA-Bestätigungscode: %1$s (gültig %2$d Minuten).
            Il suo codice di conferma ZIA: %1$s (valido %2$d minuti).

            Si vous n'êtes pas à l'origine de cette demande, ignorez ce message.
            Wenn Sie diese Anfrage nicht gestellt haben, ignorieren Sie diese Nachricht.
            Se non ha richiesto questo codice, ignori questo messaggio.
            """;

    private final UserRepository users;
    private final EmailVerificationRepository verifications;
    private final JavaMailSender mailSender;
    private final ZiaMailProperties properties;
    private final Clock clock;

    @Autowired
    public UserEmailService(UserRepository users, EmailVerificationRepository verifications, JavaMailSender mailSender,
                            ZiaMailProperties properties) {
        this(users, verifications, mailSender, properties, Clock.systemUTC());
    }

    UserEmailService(UserRepository users, EmailVerificationRepository verifications, JavaMailSender mailSender,
                     ZiaMailProperties properties, Clock clock) {
        this.users = users;
        this.verifications = verifications;
        this.mailSender = mailSender;
        this.properties = properties;
        this.clock = clock;
    }

    /** L'envoi de mails est offert aux utilisateurs ({@code zia.mail.enabled}). */
    public boolean enabled() {
        return properties.enabled();
    }

    /** Adresse validée de l'utilisateur, si l'envoi de mails est activé. */
    public Optional<String> verifiedEmail(String userUuid) {
        return enabled() ? users.findById(userUuid).map(UserEntity::getEmail) : Optional.empty();
    }

    public EmailStatus status(String username) {
        requireEnabled();
        var user = user(username);
        if (user.getEmail() != null) {
            return new EmailStatus(user.getEmail(), true, false);
        }
        return verifications.findById(user.getUuid())
                .filter(verification -> verification.getCodeHash() != null
                        && verification.getExpiresAt().isAfter(clock.instant()))
                .map(verification -> new EmailStatus(verification.getEmail(), false, true))
                .orElseGet(() -> new EmailStatus(suggestion(user), false, false));
    }

    /**
     * Envoie un code de validation à l'adresse (400 si invalide ou hors des domaines autorisés, 409 si déjà validée,
     * 429 avant le délai de renvoi, 502 si l'envoi échoue). L'adresse validée précédente est retirée. Les demandes d'un
     * même utilisateur sont sérialisées par le verrou de son compte.
     */
    @Transactional
    public EmailStatus requestCode(String username, String rawEmail) {
        requireEnabled();
        var email = address(rawEmail);
        var user = lockedUser(username);
        if (email.equals(user.getEmail())) {
            throw new UserEmailException(HttpStatus.CONFLICT, "EMAIL_ALREADY_VERIFIED");
        }
        var now = clock.instant();
        var previous = verifications.findByUserUuidForUpdate(user.getUuid());
        if (previous.isPresent() && previous.get().getSentAt().plus(properties.verification().resendDelay()).isAfter(now)) {
            throw new UserEmailException(HttpStatus.TOO_MANY_REQUESTS, "CODE_RESEND_DELAY");
        }

        var code = "%06d".formatted(RANDOM.nextInt(1_000_000));
        send(email, code);

        var verification = previous.orElseGet(EmailVerificationEntity::new);
        verification.setUserUuid(user.getUuid());
        verification.setEmail(email);
        verification.setCodeHash(hash(code));
        verification.setSentAt(now);
        verification.setExpiresAt(now.plus(properties.verification().codeTtl()));
        verification.setAttempts(0);
        verifications.save(verification);
        if (user.getEmail() != null) {
            users.updateEmail(user.getUuid(), null);
        }
        return new EmailStatus(email, false, true);
    }

    /**
     * Valide l'adresse en attente avec le code reçu (400 si aucun code, code expiré ou faux ; 429 au dernier essai
     * manqué : il faut alors demander un nouveau code). Un code consommé est effacé avec son adresse, mais pas sa date
     * d'envoi : le délai de renvoi reste appliqué.
     */
    @Transactional(noRollbackFor = UserEmailException.class)
    public EmailStatus verify(String username, String code) {
        requireEnabled();
        if (code == null || code.isBlank()) {
            throw new UserEmailException(HttpStatus.BAD_REQUEST, "CODE_INVALID");
        }
        var user = lockedUser(username);
        var verification = verifications.findByUserUuidForUpdate(user.getUuid())
                .filter(pending -> pending.getCodeHash() != null)
                .orElseThrow(() -> new UserEmailException(HttpStatus.BAD_REQUEST, "CODE_NONE"));
        if (!verification.getExpiresAt().isAfter(clock.instant())) {
            consume(verification);
            throw new UserEmailException(HttpStatus.BAD_REQUEST, "CODE_EXPIRED");
        }
        if (!MessageDigest.isEqual(hash(code.strip()).getBytes(StandardCharsets.US_ASCII),
                verification.getCodeHash().getBytes(StandardCharsets.US_ASCII))) {
            verification.setAttempts(verification.getAttempts() + 1);
            if (verification.getAttempts() >= properties.verification().maxAttempts()) {
                consume(verification);
                throw new UserEmailException(HttpStatus.TOO_MANY_REQUESTS, "CODE_ATTEMPTS_EXCEEDED");
            }
            verifications.save(verification);
            throw new UserEmailException(HttpStatus.BAD_REQUEST, "CODE_INVALID");
        }
        var email = verification.getEmail();
        consume(verification);
        users.updateEmail(user.getUuid(), email);
        return new EmailStatus(email, true, false);
    }

    /**
     * Purge quotidienne des demandes dont le délai de renvoi est écoulé et dont le code est consommé ou expiré
     * (demandes abandonnées comprises) : aucune adresse en attente n'est conservée au-delà.
     */
    @Scheduled(cron = "${zia.mail.verification.purge-cron:0 30 0 * * *}")
    @Transactional
    public void purge() {
        var now = clock.instant();
        var purged = verifications.deleteFinished(now.minus(properties.verification().resendDelay()), now);
        if (purged > 0) {
            log.info("{} demande(s) de validation d'adresse purgée(s)", purged);
        }
    }

    /** Code consommé : le code et l'adresse sont effacés, la date d'envoi reste pour le délai de renvoi. */
    private void consume(EmailVerificationEntity verification) {
        verification.setCodeHash(null);
        verification.setEmail(null);
        verifications.save(verification);
    }

    private void send(String email, String code) {
        var message = new SimpleMailMessage();
        message.setFrom(properties.from());
        message.setTo(email);
        message.setSubject(SUBJECT);
        message.setText(BODY.formatted(code, properties.verification().codeTtl().toMinutes()));
        try {
            mailSender.send(message);
        } catch (MailException e) {
            log.warn("Envoi du code de validation d'adresse impossible ({})", e.getClass().getSimpleName());
            throw new UserEmailException(HttpStatus.BAD_GATEWAY, "MAIL_SEND_FAILED");
        }
    }

    /**
     * Adresse normalisée (minuscules) : une seule boîte, sans nom affiché ni forme {@code <…>}, de 320 caractères au
     * plus et dans un domaine autorisé. Le domaine est contrôlé sur la boîte analysée, qui est aussi celle utilisée.
     * Sert aussi aux destinataires des mails envoyés depuis le chat (F25b).
     *
     * @throws UserEmailException {@code EMAIL_INVALID} ou {@code EMAIL_DOMAIN_NOT_ALLOWED} (message de l'exception)
     */
    public String address(String rawEmail) {
        var mailbox = mailbox(rawEmail);
        var at = mailbox.lastIndexOf('@');
        if (at < 1 || !properties.allowedDomains().contains(mailbox.substring(at + 1))) {
            throw new UserEmailException(HttpStatus.BAD_REQUEST, "EMAIL_DOMAIN_NOT_ALLOWED");
        }
        return mailbox;
    }

    /**
     * Adresse normalisée (minuscules), quel que soit son domaine : une seule boîte, sans nom affiché ni forme
     * {@code <…>}, de 320 caractères au plus. Sert aux destinataires d'un brouillon ouvert dans Outlook (F25d).
     *
     * @throws UserEmailException {@code EMAIL_INVALID}
     */
    public String mailbox(String rawEmail) {
        var email = rawEmail == null ? "" : rawEmail.strip().toLowerCase(Locale.ROOT);
        if (email.isEmpty() || email.length() > MAX_EMAIL_LENGTH) {
            throw new UserEmailException(HttpStatus.BAD_REQUEST, "EMAIL_INVALID");
        }
        try {
            var parsed = new InternetAddress(email, true);
            parsed.validate();
            var mailbox = parsed.getAddress();
            if (parsed.getPersonal() != null || !email.equals(mailbox)) {
                throw new AddressException("Nom affiché ou forme <adresse> refusés", email);
            }
            return mailbox;
        } catch (AddressException e) {
            throw new UserEmailException(HttpStatus.BAD_REQUEST, "EMAIL_INVALID");
        }
    }

    private String suggestion(UserEntity user) {
        var first = namePart(user.getFirstName());
        var last = namePart(user.getLastName());
        return first.isEmpty() || last.isEmpty() ? null : first + "." + last + "@" + properties.allowedDomains().getFirst();
    }

    private static String namePart(String name) {
        if (name == null) {
            return "";
        }
        return Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", "-").replaceAll("[^a-z0-9.-]", "");
    }

    private UserEntity user(String username) {
        return users.findByUsername(username)
                .orElseThrow(() -> new UserEmailException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND"));
    }

    private UserEntity lockedUser(String username) {
        return users.findByUsernameForUpdate(username)
                .orElseThrow(() -> new UserEmailException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND"));
    }

    private void requireEnabled() {
        if (!enabled()) {
            throw new UserEmailException(HttpStatus.NOT_FOUND, "MAIL_DISABLED");
        }
    }

    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 indisponible", e);
        }
    }
}
