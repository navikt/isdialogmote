package no.nav.syfo.application

import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import no.nav.syfo.domain.dialogmote.DocumentComponentDTO
import no.nav.syfo.domain.dialogmote.MotedeltakerVarselType
import no.nav.syfo.infrastructure.client.pdfgen.PdfGenClient
import no.nav.syfo.testhelper.UserConstants.ARBEIDSTAKER_FNR
import no.nav.syfo.testhelper.generator.generateDocumentComponentList
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDateTime
import java.util.UUID
import kotlin.test.assertContentEquals

class DialogmoteServiceGenerateBrevPdfTest {

    private val pdfGenClient = mockk<PdfGenClient>()

    private val dialogmoteService = DialogmoteService(
        transactionManager = mockk(),
        moteRepository = mockk(),
        dialogmotedeltakerService = mockk(),
        dialogmotestatusService = mockk(),
        behandlendeEnhetClient = mockk(),
        narmesteLederClient = mockk(),
        pdfGenClient = pdfGenClient,
        kontaktinformasjonClient = mockk(),
        varselService = mockk(),
        pdlClient = mockk(),
        pdfRepository = mockk(),
        avventRepository = mockk(),
    )

    private val callId = "callId"
    private val brevUuid = UUID.randomUUID()
    private val document = generateDocumentComponentList()
    private val datoSendt = LocalDateTime.now().minusYears(1)
    private val mottakerNavn = "Fornavn Etternavn"
    private val mottakerFodselsnummer = ARBEIDSTAKER_FNR.value
    private val pdf = byteArrayOf(0x01, 0x02)

    @BeforeEach
    fun setup() {
        clearMocks(pdfGenClient)
    }

    @Test
    fun `INNKALT generates innkalling with stored metadata`() {
        coEvery { pdfGenClient.pdfInnkalling(any(), any(), any(), any(), any()) } returns pdf

        val result = generate(MotedeltakerVarselType.INNKALT)

        assertContentEquals(pdf, result)
        coVerify(exactly = 1) {
            pdfGenClient.pdfInnkalling(callId, mottakerNavn, mottakerFodselsnummer, document, datoSendt)
        }
    }

    @Test
    fun `AVLYST generates avlysning with stored metadata`() {
        coEvery { pdfGenClient.pdfAvlysning(any(), any(), any(), any(), any()) } returns pdf

        val result = generate(MotedeltakerVarselType.AVLYST)

        assertContentEquals(pdf, result)
        coVerify(exactly = 1) {
            pdfGenClient.pdfAvlysning(callId, mottakerNavn, mottakerFodselsnummer, document, datoSendt)
        }
    }

    @Test
    fun `NYTT_TID_STED and ENDRET generate endring tid sted with stored metadata`() {
        coEvery { pdfGenClient.pdfEndringTidSted(any(), any(), any(), any(), any()) } returns pdf

        assertContentEquals(pdf, generate(MotedeltakerVarselType.NYTT_TID_STED))
        assertContentEquals(pdf, generate(MotedeltakerVarselType.ENDRET))

        coVerify(exactly = 2) {
            pdfGenClient.pdfEndringTidSted(callId, mottakerNavn, mottakerFodselsnummer, document, datoSendt)
        }
    }

    @Test
    fun `REFERAT generates referat with stored metadata`() {
        coEvery { pdfGenClient.pdfReferat(any(), any(), any()) } returns pdf

        val result = generate(MotedeltakerVarselType.REFERAT)

        assertContentEquals(pdf, result)
        coVerify(exactly = 1) { pdfGenClient.pdfReferat(callId, document, datoSendt) }
    }

    @Test
    fun `throws when document is empty and does not call pdfgen`() {
        assertThrows<IllegalStateException> {
            generate(MotedeltakerVarselType.INNKALT, document = emptyList())
        }
        coVerify(exactly = 0) { pdfGenClient.pdfInnkalling(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `throws when pdfgen fails`() {
        coEvery { pdfGenClient.pdfInnkalling(any(), any(), any(), any(), any()) } returns null

        assertThrows<RuntimeException> {
            generate(MotedeltakerVarselType.INNKALT)
        }
    }

    private fun generate(
        varselType: MotedeltakerVarselType,
        document: List<DocumentComponentDTO> = this.document,
    ): ByteArray = runBlocking {
        dialogmoteService.generateBrevPdf(
            callId = callId,
            brevUuid = brevUuid,
            varselType = varselType,
            document = document,
            datoSendt = datoSendt,
            mottakerNavn = mottakerNavn,
            mottakerFodselsnummer = mottakerFodselsnummer,
        )
    }
}
