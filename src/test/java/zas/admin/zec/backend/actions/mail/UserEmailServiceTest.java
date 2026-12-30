package zas.admin.zec.backend.actions.mail;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.util.unit.DataSize;
import zas.admin.zec.backend.actions.mail.UserEmailService.EmailStatus;
import zas.admin.zec.backend.config.properties.ZiaMailProperties;
import zas.admin.zec.backend.persistence.entity.EmailVerificationEntity;
import zas.admin.zec.backend.persistence.entity.UserEntity;
import zas.admin.zec.backend.persistence.repository.EmailVerificationRepository;
import zas.admin.zec.backend.persistence.repository.UserRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserEmailServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");
    private static final String CODE_HASH_123456 = "8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92";

    private final UserRepository users = mock(UserRepository.class);
    private final EmailVerificationRepository verifications = mock(EmailVerificationRepository.class);
    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final UserEntity user = new UserEntity();
    private UserEmailService service;

    @BeforeEach
    void setUp() {
        service = service(true);
        user.setUuid("u1");
        user.setUsername("jdoe");
        user.setFirstName("Hélène Marie");
        user.setLastName("D'Ambrosio");
        when(users.findByUsername("jdoe")).thenReturn(Optional.of(user));
        when(users.findByUsernameForUpdate("jdoe")).thenReturn(Optional.of(user));
        when(users.findById("u1")).thenReturn(Optional.of(user));
        when(verifications.findById("u1")).thenReturn(Optional.empty());
        when(verifications.findByUserUuidForUpdate("u1")).thenReturn(Optional.empty());
    }

    private UserEmailService service(boolean enabled) {
        var properties = new ZiaMailProperties(enabled, "no-reply-zia@zas.admin.ch", List.of(" ZAS.admin.ch ", ""),
                new ZiaMailProperties.Verification(Duration.ofMinutes(15), 3, Duration.ofSeconds(60)), 20,
                DataSize.ofMegabytes(10), true);
        return new UserEmailService(users, verifications, mailSender, properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void disabled_endpointsAreNotFoundAndNoAddressIsGiven() {
        user.setEmail("helene.marie@zas.admin.ch");
        var disabled = service(false);

        assertThat(disabled.enabled()).isFalse();
        assertThat(disabled.verifiedEmail("u1")).isEmpty();
        assertStatus(() -> disabled.status("jdoe"), HttpStatus.NOT_FOUND);
        assertStatus(() -> disabled.requestCode("jdoe", "a@zas.admin.ch"), HttpStatus.NOT_FOUND);
        assertStatus(() -> disabled.verify("jdoe", "123456"), HttpStatus.NOT_FOUND);
    }

    @Test
    void status_withoutAddress_suggestsFirstnameDotLastnameWithoutAccents() {
        assertThat(service.status("jdoe")).isEqualTo(new EmailStatus("helene-marie.dambrosio@zas.admin.ch", false, false));
    }

    @Test
    void status_withoutNames_hasNoSuggestion() {
        user.setLastName(null);

        assertThat(service.status("jdoe")).isEqualTo(new EmailStatus(null, false, false));
    }

    @Test
    void status_verifiedAddress() {
        user.setEmail("h.dambrosio@zas.admin.ch");

        assertThat(service.status("jdoe")).isEqualTo(new EmailStatus("h.dambrosio@zas.admin.ch", true, false));
        assertThat(service.verifiedEmail("u1")).contains("h.dambrosio@zas.admin.ch");
    }

    @Test
    void status_pendingCode_untilItExpires() {
        var verification = verification(NOW.plusSeconds(1));
        when(verifications.findById("u1")).thenReturn(Optional.of(verification));

        assertThat(service.status("jdoe")).isEqualTo(new EmailStatus("h.dambrosio@zas.admin.ch", false, true));

        verification.setExpiresAt(NOW);
        assertThat(service.status("jdoe").pending()).isFalse();

        verification.setExpiresAt(NOW.plusSeconds(1));
        verification.setCodeHash(null);
        assertThat(service.status("jdoe").pending()).as("code consommé").isFalse();
    }

    @Test
    void status_unknownUser_isNotFound() {
        assertStatus(() -> service.status("nobody"), HttpStatus.NOT_FOUND);
    }

    @Test
    void requestCode_sendsASixDigitCodeAndStoresItsHash() {
        var status = service.requestCode("jdoe", "  H.DAmbrosio@ZAS.admin.ch ");

        assertThat(status).isEqualTo(new EmailStatus("h.dambrosio@zas.admin.ch", false, true));
        var message = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(message.capture());
        assertThat(message.getValue().getFrom()).isEqualTo("no-reply-zia@zas.admin.ch");
        assertThat(message.getValue().getTo()).containsExactly("h.dambrosio@zas.admin.ch");
        assertThat(message.getValue().getText()).containsPattern("code de validation ZIA : \\d{6} \\(valable 15 minutes\\)");

        var saved = ArgumentCaptor.forClass(EmailVerificationEntity.class);
        verify(verifications).save(saved.capture());
        assertThat(saved.getValue().getUserUuid()).isEqualTo("u1");
        assertThat(saved.getValue().getEmail()).isEqualTo("h.dambrosio@zas.admin.ch");
        var code = message.getValue().getText().substring(31, 37);
        assertThat(saved.getValue().getCodeHash()).isEqualTo(sha256(code));
        assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        assertThat(saved.getValue().getAttempts()).isZero();
        verify(users, never()).updateEmail(any(), any());
    }

    @Test
    void requestCode_newAddress_removesTheVerifiedOne() {
        user.setEmail("old@zas.admin.ch");

        service.requestCode("jdoe", "new@zas.admin.ch");

        verify(users).updateEmail("u1", null);
        verify(users, never()).save(any());
    }

    @Test
    void requestCode_alreadyVerifiedAddress_isAConflict() {
        user.setEmail("h.dambrosio@zas.admin.ch");

        assertStatus(() -> service.requestCode("jdoe", "h.dambrosio@zas.admin.ch"), HttpStatus.CONFLICT);
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    void requestCode_invalidAddressOrForeignDomain_isRejected() {
        assertStatus(() -> service.requestCode("jdoe", "pas une adresse"), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.requestCode("jdoe", null), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.requestCode("jdoe", "jdoe@gmail.com"), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.requestCode("jdoe", "jdoe@sub.zas.admin.ch"), HttpStatus.BAD_REQUEST);
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    /** Le domaine est contrôlé sur la boîte analysée : ni nom affiché, ni forme <…> qui masquerait un autre domaine. */
    @Test
    void requestCode_onlyABareMailboxIsAccepted() {
        assertError(() -> service.requestCode("jdoe", "<user@outside.example>@zas.admin.ch"), HttpStatus.BAD_REQUEST,
                "EMAIL_INVALID");
        assertError(() -> service.requestCode("jdoe", "Jean <jean@zas.admin.ch>"), HttpStatus.BAD_REQUEST, "EMAIL_INVALID");
        assertError(() -> service.requestCode("jdoe", "jdoe@gmail.com"), HttpStatus.BAD_REQUEST, "EMAIL_DOMAIN_NOT_ALLOWED");
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    void requestCode_addressLongerThan320Characters_isRejected() {
        var local = "a".repeat(64);
        var domain = "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(63) + "." + "e".repeat(51) + ".zas.admin.ch";
        assertThat((local + domain).length()).isGreaterThan(320);

        assertError(() -> service.requestCode("jdoe", local + domain), HttpStatus.BAD_REQUEST, "EMAIL_INVALID");
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    void requestCode_beforeTheResendDelay_isTooManyRequests_thenAllowed() {
        var previous = verification(NOW.plusSeconds(600));
        previous.setSentAt(NOW.minusSeconds(59));
        when(verifications.findByUserUuidForUpdate("u1")).thenReturn(Optional.of(previous));

        assertStatus(() -> service.requestCode("jdoe", "a@zas.admin.ch"), HttpStatus.TOO_MANY_REQUESTS);

        previous.setSentAt(NOW.minusSeconds(60));
        previous.setAttempts(2);
        service.requestCode("jdoe", "a@zas.admin.ch");
        verify(verifications).save(previous);
        assertThat(previous.getEmail()).isEqualTo("a@zas.admin.ch");
        assertThat(previous.getAttempts()).isZero();
    }

    @Test
    void requestCode_afterAConsumedCode_keepsTheResendDelay() {
        var consumed = verification(NOW.plusSeconds(600));
        consumed.setCodeHash(null);
        consumed.setSentAt(NOW.minusSeconds(30));
        when(verifications.findByUserUuidForUpdate("u1")).thenReturn(Optional.of(consumed));

        assertStatus(() -> service.requestCode("jdoe", "a@zas.admin.ch"), HttpStatus.TOO_MANY_REQUESTS);
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    void requestCode_unknownUser_isNotFound() {
        assertStatus(() -> service.requestCode("nobody", "a@zas.admin.ch"), HttpStatus.NOT_FOUND);
    }

    @Test
    void requestCode_smtpFailure_isBadGatewayAndNothingIsStored() {
        user.setEmail("old@zas.admin.ch");
        doThrow(new MailSendException("relais injoignable")).when(mailSender).send(any(SimpleMailMessage.class));

        assertStatus(() -> service.requestCode("jdoe", "a@zas.admin.ch"), HttpStatus.BAD_GATEWAY);
        verify(verifications, never()).save(any());
        verify(users, never()).updateEmail(any(), any());
    }

    @Test
    void verify_rightCode_validatesTheAddressAndConsumesTheCode() {
        var verification = verification(NOW.plusSeconds(60));
        when(verifications.findByUserUuidForUpdate("u1")).thenReturn(Optional.of(verification));

        assertThat(service.verify("jdoe", " 123456 ")).isEqualTo(new EmailStatus("h.dambrosio@zas.admin.ch", true, false));
        verify(users).updateEmail("u1", "h.dambrosio@zas.admin.ch");
        verify(users, never()).save(any());
        assertThat(verification.getCodeHash()).isNull();
        assertThat(verification.getEmail()).isNull();
        assertThat(verification.getSentAt()).isNotNull();
        verify(verifications).save(verification);
        assertStatus(() -> service.verify("jdoe", "123456"), HttpStatus.BAD_REQUEST);
    }

    @Test
    void verify_withoutPendingCode_isBadRequest() {
        assertError(() -> service.verify("jdoe", "123456"), HttpStatus.BAD_REQUEST, "CODE_NONE");
    }

    @Test
    void verify_blankCode_isBadRequestWithoutCountingAnAttempt() {
        var verification = verification(NOW.plusSeconds(60));
        when(verifications.findByUserUuidForUpdate("u1")).thenReturn(Optional.of(verification));

        assertError(() -> service.verify("jdoe", " "), HttpStatus.BAD_REQUEST, "CODE_INVALID");
        assertError(() -> service.verify("jdoe", null), HttpStatus.BAD_REQUEST, "CODE_INVALID");
        assertThat(verification.getAttempts()).isZero();
    }

    @Test
    void verify_expiredCode_isBadRequestAndConsumed() {
        var verification = verification(NOW);
        when(verifications.findByUserUuidForUpdate("u1")).thenReturn(Optional.of(verification));

        assertError(() -> service.verify("jdoe", "123456"), HttpStatus.BAD_REQUEST, "CODE_EXPIRED");
        assertThat(verification.getCodeHash()).isNull();
        assertThat(verification.getEmail()).isNull();
        verify(verifications).save(verification);
        verify(users, never()).updateEmail(any(), any());
    }

    @Test
    void verify_wrongCode_countsAttempts_andTheLastOneConsumesTheCode() {
        var verification = verification(NOW.plusSeconds(60));
        when(verifications.findByUserUuidForUpdate("u1")).thenReturn(Optional.of(verification));

        assertStatus(() -> service.verify("jdoe", "000000"), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.verify("jdoe", "000001"), HttpStatus.BAD_REQUEST);
        assertThat(verification.getAttempts()).isEqualTo(2);
        assertThat(verification.getCodeHash()).isNotNull();

        assertError(() -> service.verify("jdoe", "000002"), HttpStatus.TOO_MANY_REQUESTS, "CODE_ATTEMPTS_EXCEEDED");
        assertThat(verification.getCodeHash()).isNull();
        assertThat(verification.getEmail()).isNull();
        assertStatus(() -> service.verify("jdoe", "123456"), HttpStatus.BAD_REQUEST);
        verify(users, never()).updateEmail(any(), any());
    }

    @Test
    void purge_deletesFinishedRequestsOnceTheResendDelayIsOver() {
        when(verifications.deleteFinished(NOW.minusSeconds(60), NOW)).thenReturn(2);

        service.purge();

        verify(verifications).deleteFinished(NOW.minusSeconds(60), NOW);
    }

    private static EmailVerificationEntity verification(Instant expiresAt) {
        var verification = new EmailVerificationEntity();
        verification.setUserUuid("u1");
        verification.setEmail("h.dambrosio@zas.admin.ch");
        verification.setCodeHash(CODE_HASH_123456);
        verification.setSentAt(NOW.minusSeconds(120));
        verification.setExpiresAt(expiresAt);
        return verification;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void assertStatus(Runnable call, HttpStatus status) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(UserEmailException.class,
                e -> assertThat(e.getStatus()).isEqualTo(status));
    }

    private static void assertError(Runnable call, HttpStatus status, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(UserEmailException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getMessage()).isEqualTo(code);
        });
    }
}
