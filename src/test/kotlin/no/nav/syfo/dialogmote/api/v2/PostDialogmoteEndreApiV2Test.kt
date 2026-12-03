package no.nav.syfo.dialogmote.api.v2

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import io.mockk.*
import no.nav.syfo.api.dto.AvlysningDTO
import no.nav.syfo.api.dto.DialogmoteDTO
import no.nav.syfo.api.dto.EndreDialogmoteDTO
import no.nav.syfo.api.dto.EndreMoteBegrunnelseBehandlerDTO
import no.nav.syfo.api.dto.EndreMoteBegrunnelseDTO
import no.nav.syfo.api.dto.EndreMoteNyBehandlerDTO
import no.nav.syfo.api.dto.NewDialogmoteDTO
import no.nav.syfo.api.endpoints.dialogmoteApiMoteEndrePath
import no.nav.syfo.api.endpoints.dialogmoteApiMoteFerdigstillPath
import no.nav.syfo.api.endpoints.dialogmoteApiV2Basepath
import no.nav.syfo.application.BehandlerVarselService
import no.nav.syfo.application.DialogmeldingService
import no.nav.syfo.domain.ForesporselType
import no.nav.syfo.domain.SvarType
import no.nav.syfo.domain.dialogmote.*
import no.nav.syfo.infrastructure.client.dialogmelding.DialogmeldingClient
import no.nav.syfo.infrastructure.database.toList
import no.nav.syfo.infrastructure.database.getFerdigstilteReferatWithoutJournalpostBehandlerList
import no.nav.syfo.infrastructure.kafka.behandler.BehandlerDialogmeldingProducer
import no.nav.syfo.infrastructure.kafka.behandler.KafkaBehandlerDialogmeldingDTO
import no.nav.syfo.infrastructure.kafka.esyfovarsel.EsyfovarselProducer
import no.nav.syfo.testhelper.*
import no.nav.syfo.testhelper.UserConstants.ARBEIDSTAKER_FNR
import no.nav.syfo.testhelper.UserConstants.VEILEDER_IDENT
import no.nav.syfo.testhelper.generator.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.*

class PostDialogmoteEndreApiV2Test {
    private val externalMockEnvironment = ExternalMockEnvironment.getInstance()
    private val database = externalMockEnvironment.database

    private val esyfovarselProducerMock = mockk<EsyfovarselProducer>(relaxed = true)
    private val behandlerDialogmeldingProducer = mockk<BehandlerDialogmeldingProducer>()
    private val dialogmeldingClient = mockk<DialogmeldingClient>(relaxed = true)
    private val behandlerVarselService = BehandlerVarselService(
        database = database,
        dialogmeldingClient = dialogmeldingClient,
        behandlerDialogmeldingProducer = behandlerDialogmeldingProducer,
    )
    private val dialogmeldingService = DialogmeldingService(behandlerVarselService)

    private val validToken = generateJWTNavIdent(
        externalMockEnvironment.environment.aadAppClient,
        externalMockEnvironment.wellKnownVeilederV2.issuer,
        VEILEDER_IDENT,
    )

    private val nyBehandlerRef = UUID.randomUUID().toString()
    private val sentDialogmeldinger = mutableListOf<KafkaBehandlerDialogmeldingDTO>()

    @BeforeEach
    fun setup() {
        justRun { esyfovarselProducerMock.sendVarselToEsyfovarsel(any()) }
        every { behandlerDialogmeldingProducer.sendDialogmelding(capture(sentDialogmeldinger)) } just Runs
    }

    @AfterEach
    fun teardown() {
        database.dropData()
        clearAllMocks()
        sentDialogmeldinger.clear()
    }

    private fun document(text: String) = listOf(
        DocumentComponentDTO(type = DocumentComponentType.PARAGRAPH, title = null, texts = listOf(text))
    )

    private fun begrunnelse(text: String) = EndreMoteBegrunnelseDTO(text, document(text))

    private fun endreDTO(
        newDialogmoteDTO: NewDialogmoteDTO,
        behandler: EndreMoteBegrunnelseBehandlerDTO?,
        tidStedChanged: Boolean,
        avlysningTilGammelBehandler: AvlysningDTO? = null,
    ) = EndreDialogmoteDTO(
        sted = if (tidStedChanged) "Et annet sted" else newDialogmoteDTO.tidSted.sted,
        tid = newDialogmoteDTO.tidSted.tid,
        videoLink = newDialogmoteDTO.tidSted.videoLink,
        arbeidstaker = begrunnelse("arbeidstaker"),
        arbeidsgiver = begrunnelse("arbeidsgiver"),
        behandler = behandler,
        avlysningTilGammelBehandler = avlysningTilGammelBehandler,
    )

    private fun avlysningGammelBehandler() = AvlysningDTO(
        begrunnelse = "Behandler er endret",
        avlysning = document("avlysning gammel behandler"),
    )

    private fun leggTilBehandler() = EndreMoteBegrunnelseBehandlerDTO(
        fritekst = "innkalling behandler",
        moteDokument = document("innkalling behandler"),
        deltaker = EndreMoteNyBehandlerDTO(
            personIdent = null,
            behandlerRef = nyBehandlerRef,
            behandlerNavn = "Ny Lege",
            behandlerKontor = "Nytt Kontor",
        ),
    )

    private fun endringBehandler() = EndreMoteBegrunnelseBehandlerDTO(
        fritekst = "endring behandler",
        moteDokument = document("endring behandler"),
        deltaker = null,
    )

    private suspend fun HttpClient.createMote(newDialogmoteDTO: NewDialogmoteDTO): String {
        postMote(validToken, newDialogmoteDTO)
        sentDialogmeldinger.clear()
        clearMocks(esyfovarselProducerMock, answers = false)
        return getMote().uuid
    }

    private suspend fun HttpClient.getMote(): DialogmoteDTO =
        getDialogmoter(validToken, ARBEIDSTAKER_FNR).body<List<DialogmoteDTO>>().first()

    private suspend fun HttpClient.endre(moteUuid: String, dto: EndreDialogmoteDTO): HttpResponse =
        post("$dialogmoteApiV2Basepath/$moteUuid$dialogmoteApiMoteEndrePath") {
            bearerAuth(validToken)
            contentType(ContentType.Application.Json)
            setBody(dto)
        }

    private fun ApplicationTestBuilder.client() = setupApiAndClient(
        behandlerVarselService = behandlerVarselService,
        esyfovarselProducer = esyfovarselProducerMock,
    )

    @Test
    fun `adds behandler to mote without behandler`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTO(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)

        val response = client.endre(moteUuid, endreDTO(newDialogmoteDTO, leggTilBehandler(), tidStedChanged = false))
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(MoteendringType.BEHANDLER_LAGT_TIL), endringer(moteUuid))

        val mote = client.getMote()
        assertEquals(Dialogmote.Status.ENDRET.name, mote.status)
        assertEquals(nyBehandlerRef, mote.behandler?.behandlerRef)
        assertEquals(listOf(MotedeltakerVarselType.INNKALT.name), mote.behandler?.varselList?.map { it.varselType })
        assertEquals(listOf("innkalling behandler"), mote.behandler?.varselList?.first()?.document?.first()?.texts)
        assertTrue(mote.arbeidstaker.varselList.any { it.varselType == MotedeltakerVarselType.ENDRET.name })
        assertTrue(mote.arbeidsgiver.varselList.any { it.varselType == MotedeltakerVarselType.ENDRET.name })

        assertEquals(1, sentDialogmeldinger.size)
        val dialogmelding = sentDialogmeldinger.first()
        assertEquals(nyBehandlerRef, dialogmelding.behandlerRef)
        assertEquals(DialogmeldingKode.INNKALLING.value, dialogmelding.dialogmeldingKode)
        assertNull(dialogmelding.dialogmeldingRefParent)
        assertEquals(dialogmelding.dialogmeldingUuid, dialogmelding.dialogmeldingRefConversation)
    }

    @Test
    fun `adds behandler and changes tid sted`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTO(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)

        val response = client.endre(moteUuid, endreDTO(newDialogmoteDTO, leggTilBehandler(), tidStedChanged = true))
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(
            listOf(MoteendringType.TID_STED, MoteendringType.BEHANDLER_LAGT_TIL),
            endringer(moteUuid),
        )
        val mote = client.getMote()
        assertEquals(1, mote.arbeidstaker.varselList.count { it.varselType == MotedeltakerVarselType.ENDRET.name })
        assertEquals(1, mote.arbeidsgiver.varselList.count { it.varselType == MotedeltakerVarselType.ENDRET.name })
        assertEquals("Et annet sted", mote.sted)
        assertEquals(nyBehandlerRef, mote.behandler?.behandlerRef)
        assertEquals(1, sentDialogmeldinger.size)
        assertEquals(DialogmeldingKode.INNKALLING.value, sentDialogmeldinger.first().dialogmeldingKode)
    }

    @Test
    fun `existing behandler gets ENDRET when tid sted changed`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTOWithBehandler(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)

        val response = client.endre(moteUuid, endreDTO(newDialogmoteDTO, endringBehandler(), tidStedChanged = true))
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(MoteendringType.TID_STED), endringer(moteUuid))

        val mote = client.getMote()
        assertEquals(Dialogmote.Status.ENDRET.name, mote.status)
        assertEquals(newDialogmoteDTO.behandler!!.behandlerRef, mote.behandler?.behandlerRef)
        assertEquals(
            listOf(MotedeltakerVarselType.ENDRET.name, MotedeltakerVarselType.INNKALT.name),
            mote.behandler?.varselList?.map { it.varselType },
        )

        assertEquals(1, sentDialogmeldinger.size)
        val dialogmelding = sentDialogmeldinger.first()
        assertEquals(DialogmeldingKode.ENDRING.value, dialogmelding.dialogmeldingKode)
        val innkallingUuid = mote.behandler!!.varselList.last().uuid
        assertEquals(innkallingUuid, dialogmelding.dialogmeldingRefConversation)
        assertEquals(innkallingUuid, dialogmelding.dialogmeldingRefParent)
    }

    @Test
    fun `replaces existing behandler and cancels old invitation`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTOWithBehandler(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)
        val gammelInnkallingUuid = client.getMote().behandler!!.varselList.single().uuid

        val response = client.endre(
            moteUuid,
            endreDTO(
                newDialogmoteDTO,
                leggTilBehandler(),
                tidStedChanged = false,
                avlysningTilGammelBehandler = avlysningGammelBehandler(),
            ),
        )
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(MoteendringType.BEHANDLER_ENDRET), endringer(moteUuid))

        val mote = client.getMote()
        assertEquals(Dialogmote.Status.ENDRET.name, mote.status)
        assertEquals(nyBehandlerRef, mote.behandler?.behandlerRef)
        assertEquals(listOf(MotedeltakerVarselType.INNKALT.name), mote.behandler?.varselList?.map { it.varselType })

        assertEquals(
            listOf(
                nyBehandlerRef to MotedeltakerVarselType.INNKALT.name,
                newDialogmoteDTO.behandler!!.behandlerRef to MotedeltakerVarselType.AVLYST.name,
                newDialogmoteDTO.behandler!!.behandlerRef to MotedeltakerVarselType.INNKALT.name,
            ),
            behandlerVarsler(moteUuid),
        )
        assertEquals(false, gammelBehandlerDeltatt(moteUuid))
        assertEquals(false, gammelBehandlerMottarReferat(moteUuid))

        assertEquals(2, sentDialogmeldinger.size)
        val avlysning = sentDialogmeldinger.first()
        assertEquals(newDialogmoteDTO.behandler.behandlerRef, avlysning.behandlerRef)
        assertEquals(DialogmeldingKode.AVLYST.value, avlysning.dialogmeldingKode)
        assertEquals(gammelInnkallingUuid, avlysning.dialogmeldingRefConversation)
        assertEquals(gammelInnkallingUuid, avlysning.dialogmeldingRefParent)

        val innkalling = sentDialogmeldinger.last()
        assertEquals(nyBehandlerRef, innkalling.behandlerRef)
        assertEquals(DialogmeldingKode.INNKALLING.value, innkalling.dialogmeldingKode)
        assertEquals(innkalling.dialogmeldingUuid, innkalling.dialogmeldingRefConversation)
        assertNull(innkalling.dialogmeldingRefParent)
    }

    @Test
    fun `returns BadRequest when replacing behandler without avlysning`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTOWithBehandler(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)

        val response = client.endre(
            moteUuid,
            endreDTO(newDialogmoteDTO, leggTilBehandler(), tidStedChanged = false),
        )
        assertEquals(HttpStatusCode.BadRequest, response.status)

        assertNoChanges(client, newDialogmoteDTO.behandler!!.behandlerRef)
    }

    @Test
    fun `referat journalforing queue contains one row after behandler replacement`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTOWithBehandler(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)

        val replaceResponse = client.endre(
            moteUuid,
            endreDTO(
                newDialogmoteDTO,
                leggTilBehandler(),
                tidStedChanged = false,
                avlysningTilGammelBehandler = avlysningGammelBehandler(),
            ),
        )
        assertEquals(HttpStatusCode.OK, replaceResponse.status)

        val ferdigstillResponse = client.post(
            "$dialogmoteApiV2Basepath/$moteUuid$dialogmoteApiMoteFerdigstillPath"
        ) {
            bearerAuth(validToken)
            contentType(ContentType.Application.Json)
            setBody(generateNewReferatDTO())
        }
        assertEquals(HttpStatusCode.OK, ferdigstillResponse.status)

        database.connection.use { connection ->
            connection.prepareStatement(
                "UPDATE MOTEDELTAKER_BEHANDLER SET mottar_referat = true WHERE mote_id = (SELECT id FROM MOTE WHERE uuid = ?)"
            ).use {
                it.setString(1, moteUuid)
                it.executeUpdate()
            }
            connection.commit()
        }

        assertEquals(1, database.getFerdigstilteReferatWithoutJournalpostBehandlerList().size)
    }

    @Test
    fun `svar from old behandler stays in old behandler conversation`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTOWithBehandler(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)
        val gammelInnkallingUuid = client.getMote().behandler!!.varselList.single().uuid

        assertEquals(
            HttpStatusCode.OK,
            client.endre(
                moteUuid,
                endreDTO(newDialogmoteDTO, endringBehandler(), tidStedChanged = true),
            ).status,
        )
        val gammeltEndringsvarselUuid = client.getMote().behandler!!.varselList
            .single { it.varselType == MotedeltakerVarselType.ENDRET.name }.uuid

        assertEquals(
            HttpStatusCode.OK,
            client.endre(
                moteUuid,
                endreDTO(
                    newDialogmoteDTO,
                    leggTilBehandler(),
                    tidStedChanged = true,
                    avlysningTilGammelBehandler = avlysningGammelBehandler(),
                ),
            ).status,
        )
        assertEquals(
            HttpStatusCode.OK,
            client.endre(
                moteUuid,
                endreDTO(newDialogmoteDTO, endringBehandler(), tidStedChanged = false),
            ).status,
        )
        val nyttEndringsvarselUuid = client.getMote().behandler!!.varselList
            .single { it.varselType == MotedeltakerVarselType.ENDRET.name }.uuid

        dialogmeldingService.handleDialogmelding(
            generateKafkaDialogmeldingDTO(
                msgType = "DIALOG_SVAR",
                personIdentPasient = ARBEIDSTAKER_FNR,
                personIdentBehandler = UserConstants.BEHANDLER_FNR,
                conversationRef = gammelInnkallingUuid,
                parentRef = UUID.randomUUID().toString(),
                innkallingMoterespons = generateInnkallingMoterespons(
                    foresporselType = ForesporselType.ENDRING,
                    svarType = SvarType.KOMMER,
                    svarTekst = "Gammel behandler svarer",
                ),
            )
        )

        assertEquals(1, antallSvarForVarsel(gammeltEndringsvarselUuid))
        assertEquals(0, antallSvarForVarsel(nyttEndringsvarselUuid))
    }

    @Test
    fun `returns BadRequest when nothing changed`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTOWithBehandler(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)

        val response = client.endre(moteUuid, endreDTO(newDialogmoteDTO, endringBehandler(), tidStedChanged = false))
        assertEquals(HttpStatusCode.BadRequest, response.status)

        assertNoChanges(client, newDialogmoteDTO.behandler!!.behandlerRef)
    }

    @Test
    fun `returns BadRequest when mote has behandler and behandler is missing`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTOWithBehandler(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)

        val response = client.endre(moteUuid, endreDTO(newDialogmoteDTO, null, tidStedChanged = true))
        assertEquals(HttpStatusCode.BadRequest, response.status)

        assertNoChanges(client, newDialogmoteDTO.behandler!!.behandlerRef)
    }

    @Test
    fun `adds behandler without fritekst`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTO(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)

        val response = client.endre(
            moteUuid,
            endreDTO(newDialogmoteDTO, leggTilBehandler().copy(fritekst = null), tidStedChanged = false),
        )
        assertEquals(HttpStatusCode.OK, response.status)

        val mote = client.getMote()
        assertEquals(nyBehandlerRef, mote.behandler?.behandlerRef)
        assertEquals("", mote.behandler?.varselList?.single()?.fritekst)
        assertEquals(1, sentDialogmeldinger.size)
    }

    @Test
    fun `returns BadRequest when mote has existing behandler and fritekst is missing`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTOWithBehandler(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)
        val response = client.endre(
            moteUuid,
            endreDTO(newDialogmoteDTO, endringBehandler().copy(fritekst = null), tidStedChanged = true),
        )
        assertEquals(HttpStatusCode.BadRequest, response.status)

        assertNoChanges(client, newDialogmoteDTO.behandler!!.behandlerRef)
    }

    @Test
    fun `returns BadRequest when mote has existing behandler and fritekst is blank`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTOWithBehandler(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)
        val response = client.endre(
            moteUuid,
            endreDTO(newDialogmoteDTO, endringBehandler().copy(fritekst = " "), tidStedChanged = true),
        )
        assertEquals(HttpStatusCode.BadRequest, response.status)

        assertNoChanges(client, newDialogmoteDTO.behandler!!.behandlerRef)
    }

    @Test
    fun `returns BadRequest when adding behandler without deltaker`() = testApplication {
        val newDialogmoteDTO = generateNewDialogmoteDTO(ARBEIDSTAKER_FNR)
        val client = client()
        val moteUuid = client.createMote(newDialogmoteDTO)

        val response = client.endre(moteUuid, endreDTO(newDialogmoteDTO, endringBehandler(), tidStedChanged = true))
        assertEquals(HttpStatusCode.BadRequest, response.status)

        assertNoChanges(client, expectedBehandlerRef = null)
    }

    private fun endringer(moteUuid: String): List<MoteendringType> =
        database.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT e.type FROM MOTEENDRING e
                INNER JOIN MOTE_STATUS_ENDRET s ON s.id = e.mote_status_endret_id
                INNER JOIN MOTE m ON m.id = s.mote_id
                WHERE m.uuid = ? ORDER BY e.id
                """,
            ).use { ps ->
                ps.setString(1, moteUuid)
                ps.executeQuery().toList { MoteendringType.valueOf(getString("type")) }
            }
        }

    private fun behandlerVarsler(moteUuid: String): List<Pair<String, String>> =
        database.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT mb.behandler_ref, mbv.varseltype
                FROM MOTEDELTAKER_BEHANDLER mb
                INNER JOIN MOTEDELTAKER_BEHANDLER_VARSEL mbv ON mbv.motedeltaker_behandler_id = mb.id
                INNER JOIN MOTE m ON m.id = mb.mote_id
                WHERE m.uuid = ?
                ORDER BY mb.id desc, mbv.created_at desc, mbv.id desc
                """,
            ).use { ps ->
                ps.setString(1, moteUuid)
                ps.executeQuery().toList { getString("behandler_ref") to getString("varseltype") }
            }
        }

    private fun antallSvarForVarsel(varselUuid: String): Int =
        database.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT COUNT(*)
                FROM MOTEDELTAKER_BEHANDLER_VARSEL_SVAR svar
                INNER JOIN MOTEDELTAKER_BEHANDLER_VARSEL varsel
                    ON varsel.id = svar.motedeltaker_behandler_varsel_id
                WHERE varsel.uuid = ?
                """,
            ).use {
                it.setString(1, varselUuid)
                it.executeQuery().use { result ->
                    result.next()
                    result.getInt(1)
                }
            }
        }

    private fun gammelBehandlerDeltatt(moteUuid: String): Boolean =
        gammelBehandlerFlagg(moteUuid, "deltatt")

    private fun gammelBehandlerMottarReferat(moteUuid: String): Boolean =
        gammelBehandlerFlagg(moteUuid, "mottar_referat")

    private fun gammelBehandlerFlagg(
        moteUuid: String,
        kolonne: String,
    ): Boolean =
        database.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT $kolonne
                FROM MOTEDELTAKER_BEHANDLER
                WHERE mote_id = (SELECT id FROM MOTE WHERE uuid = ?)
                ORDER BY created_at ASC, id ASC
                LIMIT 1
                """,
            ).use {
                it.setString(1, moteUuid)
                it.executeQuery().use { result ->
                    result.next()
                    result.getBoolean(kolonne)
                }
            }
        }

    private fun antallEndringer(): Int =
        database.connection.use { connection ->
            connection.prepareStatement("SELECT count(*) FROM MOTEENDRING").use { ps ->
                ps.executeQuery().toList { getInt(1) }.first()
            }
        }

    private suspend fun assertNoChanges(client: HttpClient, expectedBehandlerRef: String?) {
        assertEquals(0, antallEndringer())
        val mote = client.getMote()
        assertEquals(Dialogmote.Status.INNKALT.name, mote.status)
        assertEquals(expectedBehandlerRef, mote.behandler?.behandlerRef)
        assertTrue(mote.arbeidstaker.varselList.none { it.varselType == MotedeltakerVarselType.ENDRET.name })
        assertTrue(mote.arbeidsgiver.varselList.none { it.varselType == MotedeltakerVarselType.ENDRET.name })
        assertTrue(sentDialogmeldinger.isEmpty())
        verify(exactly = 0) { esyfovarselProducerMock.sendVarselToEsyfovarsel(any()) }
    }
}
