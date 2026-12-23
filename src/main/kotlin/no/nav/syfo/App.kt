package no.nav.syfo

import com.typesafe.config.ConfigFactory
import io.ktor.server.application.ApplicationStarted
import io.ktor.server.application.ApplicationStopPreparing
import io.ktor.server.config.HoconApplicationConfig
import io.ktor.server.engine.*
import io.ktor.server.netty.Netty
import no.nav.syfo.api.apiModule
import no.nav.syfo.api.authentication.getWellKnown
import no.nav.syfo.infrastructure.client.cache.ValkeyStore
import no.nav.syfo.infrastructure.database.applicationDatabase
import no.nav.syfo.infrastructure.database.databaseModule
import no.nav.syfo.application.ArbeidstakerVarselService
import no.nav.syfo.application.BehandlerVarselService
import no.nav.syfo.infrastructure.kafka.behandler.BehandlerDialogmeldingProducer
import no.nav.syfo.infrastructure.kafka.behandler.KafkaBehandlerDialogmeldingDTO
import no.nav.syfo.infrastructure.kafka.behandler.kafkaBehandlerDialogmeldingProducerConfig
import no.nav.syfo.infrastructure.kafka.esyfovarsel.EsyfovarselHendelse
import no.nav.syfo.infrastructure.kafka.esyfovarsel.EsyfovarselProducer
import no.nav.syfo.infrastructure.kafka.esyfovarsel.kafkaEsyfovarselConfig
import no.nav.syfo.infrastructure.cronjob.cronjobModule
import no.nav.syfo.application.DialogmeldingService
import no.nav.syfo.infrastructure.kafka.dialogmelding.DialogmeldingConsumer
import no.nav.syfo.infrastructure.kafka.dialogmelding.kafkaDialogmeldingConsumerConfig
import no.nav.syfo.application.DialogmotedeltakerService
import no.nav.syfo.application.DialogmotestatusService
import no.nav.syfo.infrastructure.database.repository.MoteStatusEndretRepository
import no.nav.syfo.application.IdenthendelseService
import no.nav.syfo.infrastructure.kafka.identhendelse.IdenthendelseConsumer
import no.nav.syfo.infrastructure.kafka.identhendelse.kafkaIdenthendelseConsumerConfig
import no.nav.syfo.application.JanitorService
import no.nav.syfo.infrastructure.client.dokumentporten.DokumentportenClient
import no.nav.syfo.infrastructure.client.azuread.AzureAdV2Client
import no.nav.syfo.infrastructure.client.behandlendeenhet.BehandlendeEnhetClient
import no.nav.syfo.infrastructure.client.ereg.EregClient
import no.nav.syfo.infrastructure.client.motebehov.MotebehovClient
import no.nav.syfo.infrastructure.client.narmesteleder.NarmesteLederClient
import no.nav.syfo.infrastructure.client.oppfolgingstilfelle.OppfolgingstilfelleClient
import no.nav.syfo.infrastructure.client.pdfgen.PdfGenClient
import no.nav.syfo.infrastructure.client.pdl.PdlClient
import no.nav.syfo.infrastructure.client.person.kontaktinfo.KontaktinformasjonClient
import no.nav.syfo.infrastructure.client.tokendings.TokendingsClient
import no.nav.syfo.common.tilgangskontroll.client.TilgangskontrollClient
import no.nav.syfo.common.util.ClientConfig
import no.nav.syfo.infrastructure.database.TransactionManager
import no.nav.syfo.infrastructure.database.repository.MoteRepository
import no.nav.syfo.infrastructure.database.repository.PdfRepository
import no.nav.syfo.infrastructure.kafka.janitor.JanitorEventConsumer
import no.nav.syfo.infrastructure.kafka.janitor.JanitorEventStatusProducer
import no.nav.syfo.infrastructure.kafka.janitor.kafkaJanitorEventConsumerConfig
import no.nav.syfo.infrastructure.kafka.janitor.kafkaJanitorEventProducerConfig
import no.nav.syfo.testdata.reset.TestdataResetService
import no.nav.syfo.testdata.reset.kafka.TestdataResetConsumer
import no.nav.syfo.testdata.reset.kafka.kafkaTestdataResetConsumerConfig
import io.micrometer.core.instrument.Metrics
import no.nav.syfo.infrastructure.client.dialogmelding.DialogmeldingClient
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.slf4j.LoggerFactory
import redis.clients.jedis.*

const val applicationPort = 8080

fun main() {
    val applicationState = ApplicationState()
    val logger = LoggerFactory.getLogger("ktor.application")
    logger.info("isdialogmote starting with java version: " + Runtime.version())
    val environment = Environment()

    Metrics.addRegistry(no.nav.syfo.metric.METRICS_REGISTRY)

    val behandlerDialogmeldingProducer = BehandlerDialogmeldingProducer(
        kafkaProducerBehandlerDialogmeldingBestilling = KafkaProducer<String, KafkaBehandlerDialogmeldingDTO>(
            kafkaBehandlerDialogmeldingProducerConfig(environment.kafka)
        ),
    )

    val esyfovarselProducer = EsyfovarselProducer(
        kafkaEsyfovarselProducer = KafkaProducer<String, EsyfovarselHendelse>(
            kafkaEsyfovarselConfig(environment.kafka)
        ),
    )
    val valkeyConfig = environment.valkeyConfig
    val cache = ValkeyStore(
        RedisClient.builder()
            .poolConfig(ConnectionPoolConfig())
            .hostAndPort(HostAndPort(valkeyConfig.host, valkeyConfig.port))
            .clientConfig(
                DefaultJedisClientConfig.builder()
                    .autoNegotiateProtocol(false)
                    .apply {
                        if (valkeyConfig.ssl) {
                            sslOptions(SslOptions.defaults())
                        }
                    }
                    .user(valkeyConfig.valkeyUsername)
                    .password(valkeyConfig.valkeyPassword)
                    .database(valkeyConfig.valkeyDB)
                    .build()
            )
            .build()
    )

    val azureAdV2Client = AzureAdV2Client(
        aadAppClient = environment.aadAppClient,
        aadAppSecret = environment.aadAppSecret,
        aadTokenEndpoint = environment.aadTokenEndpoint,
        valkeyStore = cache,
    )
    val tokendingsClient = TokendingsClient(
        tokenxClientId = environment.tokenxClientId,
        tokenxEndpoint = environment.tokenxEndpoint,
        tokenxPrivateJWK = environment.tokenxPrivateJWK,
    )
    val oppfolgingstilfelleClient = OppfolgingstilfelleClient(
        azureAdV2Client = azureAdV2Client,
        tokendingsClient = tokendingsClient,
        isoppfolgingstilfelleBaseUrl = environment.isoppfolgingstilfelleUrl,
        isoppfolgingstilfelleClientId = environment.isoppfolgingstilfelleClientId,
        cache = cache,
    )
    val pdlClient = PdlClient(
        azureAdV2Client = azureAdV2Client,
        pdlClientId = environment.pdlClientId,
        pdlUrl = environment.pdlUrl,
        valkeyStore = cache,
    )
    val behandlendeEnhetClient = BehandlendeEnhetClient(
        azureAdV2Client = azureAdV2Client,
        syfobehandlendeenhetBaseUrl = environment.syfobehandlendeenhetUrl,
        syfobehandlendeenhetClientId = environment.syfobehandlendeenhetClientId,
    )
    val kontaktinformasjonClient = KontaktinformasjonClient(
        azureAdV2Client = azureAdV2Client,
        cache = cache,
        clientId = environment.krrClientId,
        baseUrl = environment.krrUrl,
    )
    val pdfGenClient = PdfGenClient(
        pdfGenBaseUrl = environment.ispdfgenUrl
    )
    val tilgangskontrollClient = TilgangskontrollClient(
        oboTokenProvider = { targetClientId, token ->
            azureAdV2Client.getOnBehalfOfToken(scopeClientId = targetClientId, token = token)?.accessToken
        },
        clientConfig = ClientConfig(
            baseUrl = environment.istilgangskontrollUrl,
            clientId = environment.istilgangskontrollClientId,
        ),
    )
    val narmesteLederClient = NarmesteLederClient(
        narmesteLederBaseUrl = environment.narmestelederUrl,
        narmestelederClientId = environment.narmestelederClientId,
        azureAdV2Client = azureAdV2Client,
        tokendingsClient = tokendingsClient,
        cache = cache,
    )
    val dokumentportenClient = DokumentportenClient(
        baseUrl = environment.dokumentportenUrl,
        azureAdV2Client = azureAdV2Client,
        scopeClientId = environment.dokumentportenClientId,
    )
    val motebehovClient = MotebehovClient(
        azureAdV2Client = azureAdV2Client,
        syfomotebehovClientId = environment.syfomotebehovClientId,
        syfomotebehovBaseUrl = environment.syfomotebehovUrl,
    )
    val eregClient = EregClient(
        baseUrl = environment.eregUrl,
    )
    val dialogmeldingClient = DialogmeldingClient(
        azureAdClient = azureAdV2Client,
        url = environment.dialogmeldingUrl,
        clientId = environment.dialogmeldingClientId,
    )

    lateinit var behandlerVarselService: BehandlerVarselService
    lateinit var dialogmotestatusService: DialogmotestatusService

    val applicationEngineEnvironment = applicationEnvironment {
        log = logger
        config = HoconApplicationConfig(ConfigFactory.load())
    }
    val server = embeddedServer(
        factory = Netty,
        environment = applicationEngineEnvironment,
        configure = {
            shutdownGracePeriod = 5000
            shutdownTimeout = 10000
            connector {
                port = applicationPort
            }
            connectionGroupSize = 8
            workerGroupSize = 8
            callGroupSize = 16
        },
        module = {
            databaseModule(environment = environment)
            val transactionManager = TransactionManager(database = applicationDatabase)
            val moteRepository = MoteRepository(database = applicationDatabase)
            behandlerVarselService = BehandlerVarselService(
                database = applicationDatabase,
                dialogmeldingClient = dialogmeldingClient,
                behandlerDialogmeldingProducer = behandlerDialogmeldingProducer
            )
            val arbeidstakerVarselService = ArbeidstakerVarselService(
                esyfovarselProducer = esyfovarselProducer,
            )
            val dialogmotedeltakerService = DialogmotedeltakerService(
                database = applicationDatabase,
                arbeidstakerVarselService = arbeidstakerVarselService,
                moteRepository = moteRepository,
            )
            val pdfRepository = PdfRepository(database = applicationDatabase)
            val moteStatusEndretRepository = MoteStatusEndretRepository(
                database = applicationDatabase,
            )
            dialogmotestatusService = DialogmotestatusService(
                oppfolgingstilfelleClient = oppfolgingstilfelleClient,
                moteStatusEndretRepository = moteStatusEndretRepository,
            )

            apiModule(
                applicationState = applicationState,
                esyfovarselProducer = esyfovarselProducer,
                behandlerVarselService = behandlerVarselService,
                database = applicationDatabase,
                environment = environment,
                wellKnownSelvbetjening = getWellKnown(environment.tokenxWellKnownUrl),
                wellKnownVeilederV2 = getWellKnown(environment.azureAppWellKnownUrl),
                dialogmotestatusService = dialogmotestatusService,
                dialogmotedeltakerService = dialogmotedeltakerService,
                arbeidstakerVarselService = arbeidstakerVarselService,
                pdlClient = pdlClient,
                behandlendeEnhetClient = behandlendeEnhetClient,
                tilgangskontrollClient = tilgangskontrollClient,
                oppfolgingstilfelleClient = oppfolgingstilfelleClient,
                kontaktinformasjonClient = kontaktinformasjonClient,
                pdfGenClient = pdfGenClient,
                narmesteLederClient = narmesteLederClient,
                dokumentportenClient = dokumentportenClient,
                motebehovClient = motebehovClient,
                eregClient = eregClient,
                pdfRepository = pdfRepository,
                moteRepository = moteRepository,
                transactionManager = transactionManager,
            )
            cronjobModule(
                applicationState = applicationState,
                database = applicationDatabase,
                environment = environment,
                cache = cache,
                dialogmotestatusService = dialogmotestatusService,
                arbeidstakerVarselService = arbeidstakerVarselService,
                moteStatusEndretRepository = moteStatusEndretRepository,
                pdfRepository = pdfRepository,
                moteRepository = moteRepository,
                dialogmeldingClient = dialogmeldingClient,
            )
            monitor.subscribe(ApplicationStarted) {
                applicationState.ready = true
                logger.info(
                    "Application is ready, running Java VM ${Runtime.version()} on this number of processors: " +
                        "${Runtime.getRuntime().availableProcessors()}"
                )
                val dialogmeldingService = DialogmeldingService(
                    behandlerVarselService = behandlerVarselService,
                )
                val dialogmeldingConsumer = DialogmeldingConsumer(
                    kafkaConsumer = KafkaConsumer(kafkaDialogmeldingConsumerConfig(environment.kafka)),
                    applicationState = applicationState,
                    dialogmeldingService = dialogmeldingService
                )
                launchBackgroundTask(applicationState = applicationState) {
                    logger.info("Starting dialogmelding kafka consumer")
                    dialogmeldingConsumer.startConsumer()
                }
                val identhendelseService = IdenthendelseService(
                    database = applicationDatabase,
                    pdlClient = pdlClient,
                )
                val identhendelseConsumer = IdenthendelseConsumer(
                    kafkaConsumer = KafkaConsumer(kafkaIdenthendelseConsumerConfig(environment.kafka)),
                    applicationState = applicationState,
                    identhendelseService = identhendelseService,
                )
                launchBackgroundTask(applicationState = applicationState) {
                    identhendelseConsumer.startConsumer()
                }

                val janitorService = JanitorService(
                    database = applicationDatabase,
                    dialogmotestatusService = dialogmotestatusService,
                    moteRepository = moteRepository,
                    janitorEventStatusProducer = JanitorEventStatusProducer(
                        kafkaProducer = KafkaProducer(kafkaJanitorEventProducerConfig(environment.kafka)),
                    ),
                )

                val janitorEventConsumer = JanitorEventConsumer(
                    kafkaConsumer = KafkaConsumer(kafkaJanitorEventConsumerConfig(environment.kafka)),
                    applicationState = applicationState,
                    janitorService = janitorService,
                )
                launchBackgroundTask(applicationState = applicationState) {
                    janitorEventConsumer.startConsumer()
                }

                if (environment.isDevGcp()) {
                    val testdataResetService = TestdataResetService(
                        database = applicationDatabase,
                    )

                    val testdataResetConsumer = TestdataResetConsumer(
                        kafkaConsumer = KafkaConsumer(kafkaTestdataResetConsumerConfig(environment.kafka)),
                        applicationState = applicationState,
                        testdataResetService = testdataResetService,
                    )

                    launchBackgroundTask(applicationState = applicationState) {
                        testdataResetConsumer.startConsumer()
                    }
                }
            }
            monitor.subscribe(ApplicationStopPreparing) {
                applicationState.ready = false
            }
        }
    )

    server.start(wait = true)
}
