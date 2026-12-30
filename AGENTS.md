# AGENTS.md — copilot-backend

Backend Spring Boot de ZIA (ZAS/EAK-Copilot) : assistant RAG pour les assurances sociales suisses,
basé sur Spring AI, avec une boucle agentique (le LLM appelle des tools `@Tool`).

## Stack

- **Java 25** (records, sealed interfaces, pattern matching, `var`, `List.copyOf`…).
- **Spring Boot 4.1.x**, **Spring AI 2.0.x** (`spring-ai-openai`, `spring-ai-rag`, `spring-ai-client-chat`, pgvector).
- **PostgreSQL** + **pgvector**, migrations **Flyway** (`src/main/resources/db/migration`).
- **Maven**, **Lombok**, **MapStruct**, **Reactor** (`Flux`/`Mono`, SSE).

## Build & tests

- Utiliser `mvn` (pas `./mvnw` / `mvnw.cmd`). Privilégier le mode hors-ligne `-o` quand possible.
- Compiler : `mvn -o compile`
- Tests : `mvn -o test` ; un seul test : `mvn -o test -Dtest=NomDeLaClasseTest`
- Build complet (référence, utilisé par le `Jenkinsfile`) : `mvn clean verify`. Il exécute les tests unitaires (surefire),
  puis les tests d'intégration `*IT` (failsafe, **Docker requis**, un échec casse le build), puis le rapport de couverture
  JaCoCo (`target/site/jacoco/index.html`) et ses seuils (`jacoco.minimum.*` dans le `pom.xml`, plus des règles `PACKAGE`
  pour le cœur conversationnel : `actions.converse`, `rag*`, `tools*`). Ces seuils sont à cliquet :
  on les relève au niveau atteint, on ne les baisse jamais.
- Tests d'intégration `*IT` (Testcontainers) seuls : ex. `mvn -o test -Dtest=MigrationStartupIT`.
  `ChatModelsConfigTest` (`src/test/java/zas/admin/zec/backend/config/ChatModelsConfigTest.java`) contient un stub HTTP du LLM réutilisable.
- Contrat SSE de bout en bout : `ConversationStreamIT` (`actions/converse`), application complète avec jeton Blue,
  LLM compatible OpenAI et zia-rag simulés (serveurs HTTP embarqués scriptés) ; séquence d'événements, citations,
  persistance et Stop. Tout changement du flux de réponse s'y vérifie.
- Mockito est chargé comme agent Java (`argLine` de surefire et failsafe). Un `argLine` ajouté doit garder `@{argLine}`,
  qui porte l'agent JaCoCo.
- Sécurité des contrôleurs : `ControllerSecurityTest` (`config/security`) liste chaque endpoint avec le rôle exigé
  (`@RequireAdmin`, `@RequireUser`, `@RequireInternalUser`…) ; tout nouvel endpoint ou contrôleur s'ajoute à sa table
  `endpoints()` (`everyEndpointIsListed` échoue sinon).
- Tout nouveau code s'accompagne de ses tests ; une baisse de couverture fait échouer `verify`.
- Après une modification, valider au minimum avec `mvn -o compile` avant de conclure.

## Organisation du code (`zas.admin.zec.backend`)

- `actions/<cas d'usage>/` : controllers REST + services applicatifs (`converse`, `upload`, `authorize`,
  `api`, `summarize`, `workspace`, `alert`, `rate`…).
- `tools/` : tools Spring AI (`@Tool`) et services utilitaires (ex. `RAGTool`, `TariffService`, `document/`) ;
  `tools/mcp` : client des outils du serveur MCP zia-mcp.
- `rag/` : pipeline RAG (`remote` : client zia-rag, `token`, `validation`, traces et usage des tours).
- `config/` (dont `security/`, `properties/`), `persistence/` (`entity/`, `repository/`).

## Principes d'ingénierie (sobriété)

Les agents de code produisent souvent bien plus de code que nécessaire, sans gain de réussite
(« Don't Over-Engineer It », arXiv:2612.04613). Pour toute tâche :

- Faire le plus petit changement qui satisfait entièrement le besoin.
- Réutiliser les abstractions et les patterns d'architecture existants.
- Pas de fonctionnalité spéculative ni de dépendance inutile.
- Pas de refactoring ni de reformatage sans lien avec la demande.
- Ajouter ou mettre à jour les tests nécessaires pour vérifier le comportement demandé (seuils de couverture compris).
- Préserver les garanties existantes de sécurité et de gestion des erreurs.
- Demander l'accord avant d'élargir le périmètre d'une tâche.
- Justifier chaque fichier modifié (corps de PR).
- Préférer la simplicité à l'extensibilité prématurée.

## Conventions de code

- **Tools Spring AI** : méthodes annotées `@Tool` (nom + description claire pour guider le LLM) et
  `@ToolParam` pour les arguments fournis par le LLM. Les données **non fournies par le LLM** (userId,
  langue, workspace, conversationId, droits) transitent par le `ToolContext` ; clés en constantes réutilisables.
- Injection par constructeur (pas de `@Autowired` sur les champs).
- **Lombok** conformément à l'existant (`@Slf4j` pour le logging).
- DTO/payloads en **records** (souvent `@Builder` + validation `jakarta.validation`).
- **ChatClient** : injecter le builder qualifié (`@Qualifier(ChatClientConfig.INTERNAL_CHAT_CLIENT_BUILDER)` ou
  `VISION_CHAT_CLIENT_BUILDER`) et appeler `build()` ; jamais `ChatClient.create(...)` ni d'appel direct au `ChatModel`
  (observations et advisors communs centralisés dans `ChatClientConfig`). En test : `ChatClientConfig.builder(modèle, ObservationRegistry.NOOP)`.
- **Résilience LLM** : le modèle interne est un `ResilientChatModel` (timeouts, retry avant le premier token, circuit
  breaker, modèle de repli — `zia.llm.resilience.*`). Ne pas ajouter de retry ailleurs ; le client SDK a `maxRetries(0)`.
- **Observabilité** (package `observability`) : modèles construits avec l'`ObservationRegistry` (spans `gen_ai`, outils,
  `gen_ai.client.token.usage`) ; export OTLP désactivé par défaut (`OTEL_TRACES_EXPORT_ENABLED`). `X-Correlation-Id` :
  lu/généré par jweb (MDC `correlation`), propagé entre threads (context-propagation Reactor `auto`) et sur les appels
  sortants — tout nouveau `WebClient` interne applique `CorrelationId.webClientFilter()` ; les `RestClient` issus du
  builder Boot l'ont déjà. Usage LLM d'un tour → métriques `zia.llm.tokens` / `zia.llm.cost` (`TurnUsageEvent`).
- Respecter le style réactif existant (`Flux<Token>`, SSE) dans les flux de conversation.
- **Génération détachée** (T6) : `ConversationService.streamAnswer` lance la génération côté serveur
  (`GenerationRegistry.Generation.publish`, contexte Reactor de la requête transmis explicitement) ; les clients lisent un
  tampon rejouable d'événements numérotés (`id` SSE). Une déconnexion n'interrompt ni la génération ni les approbations ;
  reprise par `GET /api/conversations/{id}/generations/{messageId}/events` (`Last-Event-ID`), 404 une fois l'échange
  enregistré. `GET /api/conversations/{id}` expose la génération en cours (`generation`). Seul le Stop interrompt.
- Prompts LLM dans `src/main/resources/prompts/<fr|de|it>/<clé>.txt`, déclarés dans `PromptId` et servis par `PromptRegistry` (validation au démarrage : fichier présent dans les 3 langues, variables conformes ; repli sur `de`). Variables `{{nom}}` rendues par `Prompt.render` (une passe, variables exactes) La version (SHA-256 court) des prompts utilisés est tracée dans `consulted_sources.prompts` (`TurnTrace.prompts`, tools via `ToolContextKeys.recordPrompt`).
- Recherche documentaire : `RAGTool` délègue tout à zia-rag (`ZiaRagDocumentRetriever` → `ZiaRagClient`, `rag.zia-rag.*`, `ZIA_RAG_BASE_URL` obligatoire) : une requête par appel (celle du LLM), filtre sur les sources du workspace et `userId` ; nombre de documents, mode (vectoriel, BM25, hybride), reranking et seuils sont les valeurs par défaut de zia-rag (`ZIA_RAG_DEFAULT_*`, `ZIA_RAG_MIN_RERANK_SCORE`). Pas de réécriture, d'extension de requête ni de reranking dans le backend : les ajouter dans zia-rag. L'inférence du workspace reste dans `RAGTool`. Le jeton Blue de l'utilisateur va du contrôleur au tool par le contexte Reactor (`UserToken`) puis `ToolContextKeys.CTX_USER_TOKEN`. `get_documents` (`VectorStoreLookup`, recherche par métadonnées) lit toujours `vector_store` en local. La métadonnée `organizations` des documents n'est plus filtrée nulle part (tous les utilisateurs sont internes : RAG, `get_documents`, processus métier, sources et tags des paramètres) ; seuls les documents personnels (`user_uuid`) des autres utilisateurs sont exclus. La distinction interne/externe reste au niveau utilisateur (`internalUser`, `@RequireInternalUser`), à retirer plus tard.
- Mémoire conversationnelle : `ConversationMemory` fenêtre l'historique envoyé au LLM par tours (budget `zia.memory.history-token-budget`, dernier tour toujours conservé) et préfixe le résumé persistant (`conversation_summary`, prompt `conversation-summary`) au premier message gardé. La compaction est asynchrone après `saveExchange` (une à la fois par conversation, jusqu'à `compaction-ratio` du budget, jamais le dernier tour) ; `zia.memory.summary-enabled=false` désactive le résumé. L'historique complet reste utilisé pour la numérotation des `<retrieved_sources>`.
- **Agent unique** (F17) : `RAGChatService` traite toutes les conversations (`ConversationType.COMPLETE`, plus de mode
  « sans Corpus »). Le prompt `agentic-system` impose la recherche documentaire pour le domaine officiel (1er pilier, RH,
  CdC) et laisse le LLM répondre directement aux demandes générales ; `Question.ragEnabled` est ignoré (à retirer).
- **Tools** : toujours passer les callbacks par `ToolCallRecorder.wrap(...)` (journal persisté, événements SSE
  `tool_call`/`tool_result`, approbation `approval_required` des tools listés dans `zia.tools.approval.required-tools`).
- **Outils MCP** (V1a, `tools/mcp`) : les outils métier du serveur zia-mcp (ex. `list_insured_documents`) sont
  découverts par `McpToolProvider` (client SDK MCP Streamable HTTP, paresseux ; liste blanche `zia.mcp.tools`, cache
  `tools-cache-ttl`) et ajoutés à chaque tour aux tools natifs dans `RAGChatService`, donc journalisés, comptés dans le
  budget et soumis à l'approbation comme eux. `zia.mcp.enabled=false` par défaut (`ZIA_MCP_ENABLED`, `ZIA_MCP_BASE_URL`).
  Chaque requête MCP (initialisation et liste comprises) porte `Blue` (jeton de l'utilisateur du tour), `Accept-Language`
  et `X-Correlation-Id` ; aucune donnée du `ToolContext` n'est envoyée dans `_meta`. zia-mcp injoignable : outils absents
  du tour (WARN), nouvel essai après `retry-delay` ; appel en échec ou résultat `isError` : `ToolExecutionException` dont
  le message lisible est rendu au LLM. Un nouvel outil côté serveur n'est proposé qu'après ajout à la liste blanche.
  Tests : `FakeMcpServer` (serveur MCP JSON-RPC embarqué, journalise les en-têtes).
- **Documents d'un assuré** (F9a) : quand `list_insured_documents` est offert au tour, `RAGChatService` ajoute le prompt
  `insured-documents-rules` après `agentic-system` (stable par configuration) et préfixe la question du bloc
  `<detected_navs>` (`NavsDetector` : NAVS 756 compacts ou groupés, clé EAN-13, `status=valid|invalid`, dédoublonnés,
  10 au plus). L'agent décide seul d'appeler l'outil ; aucun NAVS n'est journalisé hors des arguments du tool.
- **Approbation pour la conversation** (F9a) : les tools de `zia.tools.approval.conversation-grantable-tools` (parmi
  `required-tools` ; défaut `list_insured_documents`, jamais un tool qui agit) peuvent être autorisés pour toute la
  conversation : `approval_required.conversationGrantAllowed`, décision `APPROVE_FOR_CONVERSATION` (400 si le tool ne
  s'y prête pas), autorisation persistée (`tool_approval_grant`) avant de libérer l'appel et supprimée avec la
  conversation. Autorisation illisible : l'approbation est redemandée.
- **Dossier de la conversation** (F9c, `actions/dossier`) : NAVS épinglé par l'utilisateur (`conversation_dossier`,
  supprimé avec la conversation) sous `/api/conversations/{id}/dossier` ; personne, documents et PDF lus directement
  auprès de zia-mcp (`McpToolProvider.callTool`, `DossierDocumentClient`), sans LLM ni approbation. Avec
  `list_insured_documents` offert, la question est préfixée de `<conversation_dossier navs="…"/>`. Les titres
  (`GET /api/conversations/titles`) portent `navs` (omis sans dossier) : le front en déduit son mode Dossier (F9f).
  Accès (F9g) : rôle Gaime dans le jeton Blue (`DossierAccess`, DN contenant `ou=ZAS_840_Gaime,ou=ZAS_800_Applications`) ;
  sinon `/dossier/**` répond 403 (`@RequireDossierAccess`), les outils Gaime ne sont pas offerts à l'agent et
  `/api/users/authenticated` n'annonce pas `features: ["DOSSIER"]`.
- **Citations** (F2a) : tout extrait lu avec son contenu reçoit une référence courte par tour (`ref` de `<document>` /
  `<attachment>`, via `ToolContextKeys.citationRef` et `CitationRefs`) ; l'agent écrit `[ref]`, `CitationStreamFilter`
  le remplace par `[^n]` (numéro affiché, ordre de première citation, partagé par les extraits d'une même source) et
  émet l'événement SSE `citation`. Les sources citées font foi pour l'affichage (`used` en repli) ; numéro persisté en
  fin de `chat_history.sources` et table des refs dans la trace. Les marqueurs sont retirés de l'historique envoyé au LLM.
- **Accès aux sources** (F2b, `actions/sourceview`) : `GET /api/source-documents/{id}` (métadonnées, extrait, mode
  d'affichage) et `/{id}/file` (PDF `inline`, sinon `attachment` ; `nosniff`, `CSP: sandbox`, `no-store`), où `id` est
  le `documentId` d'une source (chunk, pièce jointe ou processus). Accès : chunk public ou personnel de l'utilisateur,
  pièce jointe de ses conversations, processus ; fichier public réservé aux utilisateurs internes. Inconnu ou
  inaccessible → 404 (indistinguables). `/api/sources/{name}` désigne les sources de workspace. Tout accès à un
  `temp_source_document` passe par le propriétaire (`user_uuid`) : jamais de recherche par nom de fichier seul.
- **Tâches longues** (F8, `actions/task`) : un usage déclare un `TaskHandler` (bean, `type()` unique) et crée la tâche
  par `TaskService.submit` (entrée JSON, conversation facultative : tâche supprimée avec elle). `TaskWorker` exécute la
  file en base (`task`, réservation `FOR UPDATE SKIP LOCKED`, `zia.tasks.concurrency` par instance) sous bail renouvelé ;
  bail échu (instance arrêtée) : échec, jamais de relance automatique (effets en double). Le handler renvoie le résultat
  JSON ou lève `TaskFailedException` (message affiché à l'utilisateur) ; il tourne sans requête ni jeton Blue de
  l'utilisateur. Annuler une tâche en cours n'interrompt pas le handler : son issue est ignorée (`attempt`).
  API `/api/tasks` (« Mes tâches », `?unseen=true` pour les notifications, `cancel`, `retry`, `seen`).
- **Artefacts** (F4a, `actions/artifact`) : productions de ZIA rattachées à une conversation (`artifact`, supprimés
  avec elle), type `document` en Markdown, une seule version courante modifiable par l'agent (outils `create_document`,
  `read_document`, `edit_document` de `ArtifactTool`, remplacements ciblés `find`/`replace` uniques, tout ou rien) et
  par l'utilisateur (`PUT /api/conversations/{id}/artifacts/{artifactId}`). Accès toujours filtré par propriétaire et
  conversation ; les refus (`ArtifactException`) sont rendus à l'agent en message, au front en 400/404. Export
  (F4a2, `ArtifactExporter`) : `GET …/artifacts/{artifactId}/export?format=docx|pdf`, Markdown CommonMark et tableaux
  GFM vers DOCX (POI XWPF) ou PDF (openhtmltopdf) ; HTML brut échappé, aucune ressource externe chargée.
- **Présentations** (F24a, ctions/artifact) : type d'artefact presentation, contenu = plan JSON (Presentation :
  diapositives 	itle, content ou 	wo_columns, puces sur trois niveaux par indentation, notes), validé et normalisé
  à chaque écriture. Outils create_presentation, ead_presentation, dit_presentation (PresentationTool, liste
  complète ou remplacement par numéro). PresentationRenderer remplit le modèle officiel
  src/main/resources/templates/zas_pptx_default.pptx (POI XSLF, diapositives d'exemple retirées, pied de page
  « titre / date » et numéro copiés de la mise en page) : xport?format=pptx et aperçu
  GET …/artifacts/{artifactId}/slides/{n} (PNG 1280 px, ETag). Sans Arial dans l'image, les aperçus utilisent la
  police de repli (DejaVu Sans) ; le PPTX garde celle du modèle. Les outils d'un type ignorent les artefacts de l'autre.
- **Langues sources validées** (F29, `actions/translation`) : liste tenue par les administrateurs
  (`translation_source_language` : code ISO 639-1, date de validation, remarque), lue par tous
  (`GET /api/translation/source-languages`) pour l'aide ; purement informative, sans effet sur les outils de traduction.
- **Adresse mail de l'utilisateur** (F25a, `actions/mail`, `zia.mail.*`) : validée par un code à 6 chiffres envoyé
  par SMTP (`/api/users/me/email`, `POST …/verify`) ; seule une adresse validée est stockée (`users.email`), le code
  en attente l'est haché (`email_verification`, purgée chaque jour). `users.email` n'est modifiée que par
  `UserRepository.updateEmail` (colonne `updatable = false`). Erreurs `UserEmailException` : code court dans `MESSAGE`
  (`EMAIL_INVALID`, `CODE_EXPIRED`…). Feature `MAIL` si le mail est activé et l'utilisateur actif avec le rôle USER.
- **Envoi de mail** (F25b, tool `send_email` = `MailTool`, `MailSendService`) : proposé seulement si l'utilisateur a une
  adresse validée (From = cette adresse, ou `zia.mail.from` + Reply-To si `zia.mail.send-as-user=false`). Approbation
  **modifiable** (`zia.tools.approval.editable-tools`, délai `editable-timeout`) : `approval_required` porte les
  arguments complets et `editable: true`, la décision `APPROVE` peut renvoyer des `arguments` modifiés (exécutés et
  tracés à la place de l'original). Journal `mail_log` sans le corps du mail (nLPD).

## Bonnes pratiques

- Ne pas casser les chemins existants (sécurité par clé d'API de `/api/public/v1/**`, API publique à reconstruire en V5) ni `ConversationService` lors de
  refactorings progressifs.
- Lors d'un remplacement par étapes, marquer l'ancien code `@Deprecated(forRemoval = true)` avec un
  commentaire expliquant la suite, plutôt que de tout supprimer d'un coup.
- Ne pas committer de secrets ni de keystores (`*.p12`) ; les profils de config sont dans
  `src/main/resources/application*.yml`.

## Git

- Base d'intégration : `develop` ; production : `master`. Jamais de commit direct sur ces branches.
- Branches de travail : `feature/<nom>` (ou `chore/…`, `bugfix/…`) depuis `develop`, PR vers `develop`.
- Release : `release/<version>` depuis `develop` vers `master`.
- Messages de commit au format Conventional Commits (`feat: …`, `fix: …`, `chore: …`).
