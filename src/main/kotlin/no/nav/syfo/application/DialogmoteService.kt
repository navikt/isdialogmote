package no.nav.syfo.application

import no.nav.syfo.api.authentication.getNAVIdentFromToken
import no.nav.syfo.api.dto.AvlysningDTO
import no.nav.syfo.api.dto.AvlysningTilMottakereDTO
import no.nav.syfo.api.dto.EndreDialogmoteDTO
import no.nav.syfo.api.dto.EndreMoteBegrunnelseBehandlerDTO
import no.nav.syfo.api.dto.EndreMoteNyBehandlerDTO
import no.nav.syfo.api.dto.EndretTidStedDTO
import no.nav.syfo.api.dto.NewDialogmoteDTO
import no.nav.syfo.api.dto.NewReferatDTO
import no.nav.syfo.api.dto.toNewDialogmote
import no.nav.syfo.api.dto.toNewReferat
import no.nav.syfo.application.exception.ConflictException
import no.nav.syfo.application.exception.PdfGoneException
import no.nav.syfo.domain.Personident
import no.nav.syfo.domain.EnhetNr
import no.nav.syfo.domain.Virksomhetsnummer
import no.nav.syfo.domain.dialogmote.ArbeidstakerBrev
import no.nav.syfo.domain.dialogmote.Dialogmote
import no.nav.syfo.domain.dialogmote.DialogmoteSvarType
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerBehandler
import no.nav.syfo.domain.dialogmote.DocumentComponentDTO
import no.nav.syfo.domain.dialogmote.MoteendringType
import no.nav.syfo.domain.dialogmote.MotedeltakerVarselType
import no.nav.syfo.domain.dialogmote.NarmesteLederBrev
import no.nav.syfo.domain.dialogmote.Referat
import no.nav.syfo.domain.dialogmote.anyActive
import no.nav.syfo.domain.dialogmote.findInnkallingVarselUuid
import no.nav.syfo.domain.dialogmote.findParentVarselId
import no.nav.syfo.domain.dialogmote.finnEndringer
import no.nav.syfo.domain.dialogmote.latest
import no.nav.syfo.infrastructure.client.behandlendeenhet.BehandlendeEnhetClient
import no.nav.syfo.infrastructure.client.behandlendeenhet.getEnhetId
import no.nav.syfo.infrastructure.client.narmesteleder.NarmesteLederClient
import no.nav.syfo.infrastructure.client.narmesteleder.NarmesteLederRelasjonDTO
import no.nav.syfo.infrastructure.client.pdfgen.PdfGenClient
import no.nav.syfo.infrastructure.client.pdl.PdlClient
import no.nav.syfo.infrastructure.client.person.kontaktinfo.KontaktinformasjonClient
import no.nav.syfo.infrastructure.database.createMoteendringer
import no.nav.syfo.infrastructure.database.createMotedeltakerBehandler
import no.nav.syfo.infrastructure.database.createMotedeltakerVarselArbeidsgiver
import no.nav.syfo.infrastructure.database.createMotedeltakerVarselArbeidstaker
import no.nav.syfo.infrastructure.database.createMotedeltakerVarselBehandler
import no.nav.syfo.infrastructure.database.createNewDialogmoteWithReferences
import no.nav.syfo.infrastructure.database.createNewReferat
import no.nav.syfo.infrastructure.database.updateMoteTidSted
import no.nav.syfo.infrastructure.database.updateMoteTildeltVeileder
import no.nav.syfo.infrastructure.database.updateMotedeltakerBehandler
import no.nav.syfo.infrastructure.database.updateReferat
import net.logstash.logback.argument.StructuredArguments
import no.nav.syfo.api.callIdArgument
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerArbeidsgiverVarsel
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.time.LocalDateTime
import java.util.*

private val log: Logger = LoggerFactory.getLogger(DialogmoteService::class.java)

class DialogmoteService(
    private val transactionManager: ITransactionManager,
    private val moteRepository: IMoteRepository,
    private val dialogmotedeltakerService: DialogmotedeltakerService,
    private val dialogmotestatusService: DialogmotestatusService,
    private val behandlendeEnhetClient: BehandlendeEnhetClient,
    private val narmesteLederClient: NarmesteLederClient,
    private val pdfGenClient: PdfGenClient,
    private val kontaktinformasjonClient: KontaktinformasjonClient,
    private val varselService: VarselService,
    private val pdlClient: PdlClient,
    private val pdfRepository: IPdfRepository,
    private val avventRepository: IAvventRepository
) {
    fun getDialogmote(moteUUID: UUID): Dialogmote =
        moteRepository.getMote(moteUUID)

    fun getDialogmoteList(personident: Personident): List<Dialogmote> =
        moteRepository.getMoterFor(personident)

    fun getDialogmoteList(enhetNr: EnhetNr): List<Dialogmote> =
        moteRepository.getDialogmoteList(enhetNr)

    fun getDialogmoteUnfinishedList(enhetNr: EnhetNr): List<Dialogmote> =
        moteRepository.getUnfinishedMoterForEnhet(enhetNr)

    fun getDialogmoteUnfinishedListForVeilederIdent(veilederIdent: String): List<Dialogmote> =
        moteRepository.getUnfinishedMoterForVeileder(veilederIdent)

    suspend fun createMoteinnkalling(
        newDialogmoteDTO: NewDialogmoteDTO,
        callId: String,
        token: String,
    ) {
        val personident = Personident(newDialogmoteDTO.arbeidstaker.personIdent)
        val virksomhetsnummer = Virksomhetsnummer(newDialogmoteDTO.arbeidsgiver.virksomhetsnummer)

        val isAnyUnfinishedDialogmoter = getDialogmoteList(personident).filter {
            it.arbeidsgiver.virksomhetsnummer == virksomhetsnummer
        }.anyActive()

        if (isAnyUnfinishedDialogmoter) {
            throw ConflictException("Denied access to create Dialogmote: unfinished Dialogmote exists for Personident")
        }

        val narmesteLeder = narmesteLederClient.activeLeder(
            personident = personident,
            virksomhetsnummer = virksomhetsnummer,
            callId = callId,
            token = token,
        )

        val arbeidstakernavn = pdlClient.navn(personident)

        val behandlendeEnhetDTO = behandlendeEnhetClient.getEnhet(
            callId = callId,
            personident = personident,
            token = token,
        ) ?: throw RuntimeException("Failed to request (or missing) BehandlendeEnhet of Person")

        val newDialogmote = newDialogmoteDTO.toNewDialogmote(
            requestByNAVIdent = getNAVIdentFromToken(token),
            navEnhet = EnhetNr(behandlendeEnhetDTO.getEnhetId()),
        )

        val pdfInnkallingArbeidstaker = pdfGenClient.pdfInnkalling(
            callId = callId,
            mottakerNavn = arbeidstakernavn,
            mottakerFodselsnummer = personident.value,
            pdfContent = newDialogmoteDTO.arbeidstaker.innkalling,
        ) ?: throw RuntimeException("Failed to request PDF - Innkalling Arbeidstaker")

        val pdfInnkallingArbeidsgiver = pdfGenClient.pdfInnkalling(
            callId = callId,
            mottakerNavn = narmesteLeder?.narmesteLederNavn ?: narmesteLeder?.virksomhetsnavn,
            pdfContent = newDialogmoteDTO.arbeidsgiver.innkalling,
        ) ?: throw RuntimeException("Failed to request PDF - Innkalling Arbeidsgiver")

        val pdfInnkallingBehandler = newDialogmoteDTO.behandler?.let {
            pdfGenClient.pdfInnkalling(
                callId = callId,
                mottakerNavn = newDialogmoteDTO.behandler.behandlerNavn,
                pdfContent = it.innkalling,
            ) ?: throw RuntimeException("Failed to request PDF - Innkalling Behandler")
        }

        val digitalVarsling = isDigitalVarselEnabled(
            personident = personident,
            token = token,
            callId = callId,
        )

        transactionManager.run { transaction ->
            val createdDialogmoteIdentifiers = transaction.connection.createNewDialogmoteWithReferences(
                commit = false,
                newDialogmote = newDialogmote,
            )
            dialogmotestatusService.createMoteStatusEndring(
                callId = callId,
                connection = transaction.connection,
                newDialogmote = newDialogmote,
                dialogmoteId = createdDialogmoteIdentifiers.dialogmoteIdPair.first,
                dialogmoteStatus = newDialogmote.status,
                opprettetAv = newDialogmote.opprettetAv,
                token = token,
            )
            avventRepository.getActiveAvvent(
                transaction = transaction,
                personident = personident,
            )?.let { activeAvvent ->
                avventRepository.setLukket(activeAvvent.uuid, transaction)
            }
            createAndSendVarsel(
                connection = transaction.connection,
                dialogmoteId = createdDialogmoteIdentifiers.dialogmoteIdPair.first,
                arbeidstakerId = createdDialogmoteIdentifiers.motedeltakerArbeidstakerIdPair.first,
                arbeidstakernavn = arbeidstakernavn,
                arbeidsgiverId = createdDialogmoteIdentifiers.motedeltakerArbeidsgiverIdPair.first,
                behandlerId = createdDialogmoteIdentifiers.motedeltakerBehandlerIdPair?.first,
                behandlerRef = newDialogmote.behandler?.behandlerRef,
                behandlerParentVarselId = null,
                behandlerInnkallingUuid = null,
                arbeidstakerPersonIdent = newDialogmote.arbeidstaker.personident,
                pdfArbeidstaker = pdfInnkallingArbeidstaker,
                pdfArbeidsgiver = pdfInnkallingArbeidsgiver,
                pdfBehandler = pdfInnkallingBehandler,
                narmesteLeder = narmesteLeder,
                varselType = MotedeltakerVarselType.INNKALT,
                fritekstArbeidstaker = newDialogmote.arbeidstaker.fritekstInnkalling.orEmpty(),
                fritekstArbeidsgiver = newDialogmote.arbeidsgiver.fritekstInnkalling.orEmpty(),
                fritekstBehandler = newDialogmote.behandler?.fritekstInnkalling.orEmpty(),
                documentArbeidstaker = newDialogmoteDTO.arbeidstaker.innkalling,
                documentArbeidsgiver = newDialogmoteDTO.arbeidsgiver.innkalling,
                documentBehandler = newDialogmoteDTO.behandler?.innkalling ?: emptyList(),
                motetidspunkt = newDialogmoteDTO.tidSted.tid,
                digitalArbeidstakerVarsling = digitalVarsling,
                virksomhetsnummer = virksomhetsnummer,
                token = token,
                callId = callId,
            )
        }
    }

    suspend fun avlysMoteinnkalling(
        callId: String,
        dialogmote: Dialogmote,
        avlysningTilMottakere: AvlysningTilMottakereDTO,
        token: String,
    ) {
        val avlystDialogmote = dialogmote.avlysInnkalling()
        if (avlystDialogmote.behandler != null && avlysningTilMottakere.behandler == null) {
            throw IllegalArgumentException("Failed to Avlys Dialogmote: missing behandler")
        }

        val arbeidstakernavn = pdlClient.navn(avlystDialogmote.arbeidstaker.personident)
        val virksomhetsnummer = avlystDialogmote.arbeidsgiver.virksomhetsnummer
        val narmesteLeder = narmesteLederClient.activeLeder(
            personident = avlystDialogmote.arbeidstaker.personident,
            virksomhetsnummer = virksomhetsnummer,
            callId = callId,
            token = token,
        )

        val pdfAvlysningArbeidstaker = pdfGenClient.pdfAvlysning(
            callId = callId,
            mottakerNavn = arbeidstakernavn,
            mottakerFodselsnummer = avlystDialogmote.arbeidstaker.personident.value,
            pdfContent = avlysningTilMottakere.arbeidstaker.avlysning,
        ) ?: throw RuntimeException("Failed to request PDF - Avlysning Arbeidstaker")

        val pdfAvlysningArbeidsgiver = pdfGenClient.pdfAvlysning(
            callId = callId,
            mottakerNavn = narmesteLeder?.narmesteLederNavn ?: narmesteLeder?.virksomhetsnavn,
            pdfContent = avlysningTilMottakere.arbeidsgiver.avlysning,
        ) ?: throw RuntimeException("Failed to request PDF - Avlysning Arbeidsgiver")

        val pdfAvlysningBehandler = avlysningTilMottakere.behandler?.let {
            pdfGenClient.pdfAvlysning(
                callId = callId,
                mottakerNavn = avlystDialogmote.behandler?.behandlerNavn,
                pdfContent = it.avlysning,
            ) ?: throw RuntimeException("Failed to request PDF - Avlysning Behandler")
        }

        val digitalVarsling = isDigitalVarselEnabled(
            personident = avlystDialogmote.arbeidstaker.personident,
            token = token,
            callId = callId,
        )

        transactionManager.run { transaction ->
            dialogmotestatusService.updateMoteStatus(
                callId = callId,
                connection = transaction.connection,
                dialogmote = avlystDialogmote,
                newDialogmoteStatus = Dialogmote.Status.AVLYST,
                opprettetAv = getNAVIdentFromToken(token),
                token = token,
            )
            dialogmotedeltakerService.slettBrukeroppgaverPaMote(
                dialogmote = avlystDialogmote
            )
            createAndSendVarsel(
                connection = transaction.connection,
                dialogmoteId = avlystDialogmote.id,
                arbeidstakerId = avlystDialogmote.arbeidstaker.id,
                arbeidstakernavn = arbeidstakernavn,
                arbeidsgiverId = avlystDialogmote.arbeidsgiver.id,
                behandlerId = avlystDialogmote.behandler?.id,
                behandlerRef = avlystDialogmote.behandler?.behandlerRef,
                behandlerParentVarselId = avlystDialogmote.behandler?.findParentVarselId(),
                behandlerInnkallingUuid = avlystDialogmote.behandler?.findInnkallingVarselUuid(),
                arbeidstakerPersonIdent = avlystDialogmote.arbeidstaker.personident,
                pdfArbeidstaker = pdfAvlysningArbeidstaker,
                pdfArbeidsgiver = pdfAvlysningArbeidsgiver,
                pdfBehandler = pdfAvlysningBehandler,
                narmesteLeder = narmesteLeder,
                varselType = MotedeltakerVarselType.AVLYST,
                fritekstArbeidstaker = avlysningTilMottakere.arbeidstaker.begrunnelse,
                fritekstArbeidsgiver = avlysningTilMottakere.arbeidsgiver.begrunnelse,
                documentArbeidstaker = avlysningTilMottakere.arbeidstaker.avlysning,
                documentArbeidsgiver = avlysningTilMottakere.arbeidsgiver.avlysning,
                documentBehandler = avlysningTilMottakere.behandler?.avlysning ?: emptyList(),
                motetidspunkt = avlystDialogmote.tidStedList.latest()!!.tid,
                digitalArbeidstakerVarsling = digitalVarsling,
                virksomhetsnummer = virksomhetsnummer,
                token = token,
                callId = callId,
            )
        }
    }

    suspend fun nyttMoteinnkallingTidSted(
        callId: String,
        dialogmote: Dialogmote,
        endretTidSted: EndretTidStedDTO,
        token: String,
    ) {
        val endretDialogmote = dialogmote.nyttTidSted()
        if (dialogmote.behandler != null && endretTidSted.behandler == null) {
            throw IllegalArgumentException("Failed to change tid/sted: missing behandler")
        }
        val virksomhetsnummer = endretDialogmote.arbeidsgiver.virksomhetsnummer
        val arbeidstakernavn = pdlClient.navn(endretDialogmote.arbeidstaker.personident)
        val narmesteLeder = narmesteLederClient.activeLeder(
            personident = endretDialogmote.arbeidstaker.personident,
            virksomhetsnummer = virksomhetsnummer,
            callId = callId,
            token = token,
        )

        val pdfEndringArbeidstaker = pdfGenClient.pdfEndringTidSted(
            callId = callId,
            mottakerNavn = arbeidstakernavn,
            mottakerFodselsnummer = endretDialogmote.arbeidstaker.personident.value,
            pdfContent = endretTidSted.arbeidstaker.endringsdokument,
        ) ?: throw RuntimeException("Failed to request PDF - EndringTidSted Arbeidstaker")

        val pdfEndringArbeidsgiver = pdfGenClient.pdfEndringTidSted(
            callId = callId,
            mottakerNavn = narmesteLeder?.narmesteLederNavn ?: narmesteLeder?.virksomhetsnavn,
            pdfContent = endretTidSted.arbeidsgiver.endringsdokument,
        ) ?: throw RuntimeException("Failed to request PDF - EndringTidSted Arbeidsgiver")

        val pdfEndringBehandler = endretTidSted.behandler?.let {
            pdfGenClient.pdfEndringTidSted(
                callId = callId,
                mottakerNavn = endretDialogmote.behandler?.behandlerNavn,
                pdfContent = it.endringsdokument,
            ) ?: throw RuntimeException("Failed to request PDF - EndringTidSted Behandler")
        }

        val digitalVarsling = isDigitalVarselEnabled(
            personident = endretDialogmote.arbeidstaker.personident,
            token = token,
            callId = callId,
        )

        transactionManager.run { transaction ->
            transaction.connection.updateMoteTidSted(
                commit = false,
                moteId = endretDialogmote.id,
                newDialogmoteTidSted = endretTidSted,
            )
            dialogmotestatusService.updateMoteStatus(
                callId = callId,
                connection = transaction.connection,
                dialogmote = endretDialogmote,
                newDialogmoteStatus = Dialogmote.Status.NYTT_TID_STED,
                opprettetAv = getNAVIdentFromToken(token),
                token = token,
            )
            dialogmotedeltakerService.slettBrukeroppgaverPaMote(
                dialogmote = endretDialogmote
            )
            createAndSendVarsel(
                connection = transaction.connection,
                dialogmoteId = endretDialogmote.id,
                arbeidstakerId = endretDialogmote.arbeidstaker.id,
                arbeidsgiverId = endretDialogmote.arbeidsgiver.id,
                behandlerId = endretDialogmote.behandler?.id,
                behandlerRef = endretDialogmote.behandler?.behandlerRef,
                behandlerParentVarselId = endretDialogmote.behandler?.findParentVarselId(),
                behandlerInnkallingUuid = endretDialogmote.behandler?.findInnkallingVarselUuid(),
                arbeidstakerPersonIdent = endretDialogmote.arbeidstaker.personident,
                arbeidstakernavn = arbeidstakernavn,
                pdfArbeidstaker = pdfEndringArbeidstaker,
                pdfArbeidsgiver = pdfEndringArbeidsgiver,
                pdfBehandler = pdfEndringBehandler,
                narmesteLeder = narmesteLeder,
                varselType = MotedeltakerVarselType.NYTT_TID_STED,
                fritekstArbeidstaker = endretTidSted.arbeidstaker.begrunnelse,
                fritekstArbeidsgiver = endretTidSted.arbeidsgiver.begrunnelse,
                documentArbeidstaker = endretTidSted.arbeidstaker.endringsdokument,
                documentArbeidsgiver = endretTidSted.arbeidsgiver.endringsdokument,
                documentBehandler = endretTidSted.behandler?.endringsdokument ?: emptyList(),
                motetidspunkt = endretTidSted.tid,
                digitalArbeidstakerVarsling = digitalVarsling,
                virksomhetsnummer = virksomhetsnummer,
                token = token,
                callId = callId,
            )
        }
    }

    suspend fun endreMote(
        callId: String,
        existingDialogmote: Dialogmote,
        endreDialogmoteDTO: EndreDialogmoteDTO,
        token: String,
    ) {
        val endretDialogmote = existingDialogmote.endre()
        val behandlerEndring = BehandlerEndring.from(
            currentBehandler = existingDialogmote.behandler,
            behandlerDTO = endreDialogmoteDTO.behandler,
            avlysningTilGammelBehandler = endreDialogmoteDTO.avlysningTilGammelBehandler,
        )

        val moteendringTypes = existingDialogmote.finnEndringer(endreDialogmoteDTO)
        if (moteendringTypes.isEmpty()) {
            throw IllegalArgumentException("Failed to change dialogmote: nothing changed")
        }

        val virksomhetsnummer = endretDialogmote.arbeidsgiver.virksomhetsnummer
        val arbeidstakernavn = pdlClient.navn(endretDialogmote.arbeidstaker.personident)
        val narmesteLeder = narmesteLederClient.activeLeder(
            personident = endretDialogmote.arbeidstaker.personident,
            virksomhetsnummer = virksomhetsnummer,
            callId = callId,
            token = token,
        )

        val pdfEndringArbeidstaker = pdfGenClient.pdfEndringTidSted(
            callId = callId,
            mottakerNavn = arbeidstakernavn,
            mottakerFodselsnummer = endretDialogmote.arbeidstaker.personident.value,
            pdfContent = endreDialogmoteDTO.arbeidstaker.endringsdokument,
        ) ?: throw RuntimeException("Failed to request PDF - Endring Arbeidstaker")

        val pdfEndringArbeidsgiver = pdfGenClient.pdfEndringTidSted(
            callId = callId,
            mottakerNavn = narmesteLeder?.narmesteLederNavn ?: narmesteLeder?.virksomhetsnavn,
            pdfContent = endreDialogmoteDTO.arbeidsgiver.endringsdokument,
        ) ?: throw RuntimeException("Failed to request PDF - Endring Arbeidsgiver")

        val behandlerVarsel = when (behandlerEndring) {
            BehandlerEndring.IngenBehandler -> null
            is BehandlerEndring.MedBehandler -> BehandlerVarsel(
                endring = behandlerEndring,
                pdf = createBehandlerPdf(behandlerEndring = behandlerEndring, callId = callId),
                avlysningsPdf = when (behandlerEndring) {
                    is BehandlerEndring.ErstattetBehandler -> pdfGenClient.pdfAvlysning(
                        callId = callId,
                        mottakerNavn = behandlerEndring.gammelBehandler.behandlerNavn,
                        pdfContent = behandlerEndring.avlysning.avlysning,
                    ) ?: throw RuntimeException("Failed to request PDF - Avlysning Gammel Behandler")
                    else -> null
                },
            )
        }

        val digitalVarsling = isDigitalVarselEnabled(
            personident = endretDialogmote.arbeidstaker.personident,
            token = token,
            callId = callId,
        )

        transactionManager.run { transaction ->
            val connection = transaction.connection
            if (MoteendringType.TID_STED in moteendringTypes) {
                connection.updateMoteTidSted(
                    commit = false,
                    moteId = endretDialogmote.id,
                    newDialogmoteTidSted = endreDialogmoteDTO,
                )
            }

            val moteStatusEndretId = dialogmotestatusService.updateMoteStatus(
                callId = callId,
                connection = connection,
                dialogmote = endretDialogmote,
                newDialogmoteStatus = Dialogmote.Status.ENDRET,
                opprettetAv = getNAVIdentFromToken(token),
                token = token,
                isBehandlerMotedeltaker = behandlerEndring !is BehandlerEndring.IngenBehandler,
            )
            connection.createMoteendringer(
                moteStatusEndretId = moteStatusEndretId,
                types = moteendringTypes,
            )
            dialogmotedeltakerService.slettBrukeroppgaverPaMote(
                dialogmote = endretDialogmote
            )
            createAndSendVarsel(
                connection = connection,
                dialogmoteId = endretDialogmote.id,
                arbeidstakerId = endretDialogmote.arbeidstaker.id,
                arbeidsgiverId = endretDialogmote.arbeidsgiver.id,
                behandlerId = null,
                behandlerRef = null,
                behandlerParentVarselId = null,
                behandlerInnkallingUuid = null,
                arbeidstakerPersonIdent = endretDialogmote.arbeidstaker.personident,
                arbeidstakernavn = arbeidstakernavn,
                pdfArbeidstaker = pdfEndringArbeidstaker,
                pdfArbeidsgiver = pdfEndringArbeidsgiver,
                pdfBehandler = null,
                narmesteLeder = narmesteLeder,
                varselType = MotedeltakerVarselType.ENDRET,
                fritekstArbeidstaker = endreDialogmoteDTO.arbeidstaker.begrunnelse,
                fritekstArbeidsgiver = endreDialogmoteDTO.arbeidsgiver.begrunnelse,
                documentArbeidstaker = endreDialogmoteDTO.arbeidstaker.endringsdokument,
                documentArbeidsgiver = endreDialogmoteDTO.arbeidsgiver.endringsdokument,
                motetidspunkt = endreDialogmoteDTO.tid,
                digitalArbeidstakerVarsling = digitalVarsling,
                virksomhetsnummer = virksomhetsnummer,
                token = token,
                callId = callId,
            )

            if (behandlerVarsel != null) {
                lagreOgSendBehandlerVarsel(
                    connection = connection,
                    dialogmote = endretDialogmote,
                    behandlerVarsel = behandlerVarsel,
                    motetidspunkt = endreDialogmoteDTO.tid,
                    token = token,
                    callId = callId,
                )
            }
        }
    }

    private suspend fun createBehandlerPdf(
        behandlerEndring: BehandlerEndring.MedBehandler,
        callId: String,
    ): ByteArray = when (behandlerEndring) {
        is BehandlerEndring.NyBehandler -> pdfGenClient.pdfInnkalling(
            callId = callId,
            mottakerNavn = behandlerEndring.deltaker.behandlerNavn,
            pdfContent = behandlerEndring.dto.moteDokument,
        ) ?: throw RuntimeException("Failed to request PDF - Innkalling Behandler")
        is BehandlerEndring.ErstattetBehandler -> pdfGenClient.pdfInnkalling(
            callId = callId,
            mottakerNavn = behandlerEndring.deltaker.behandlerNavn,
            pdfContent = behandlerEndring.dto.moteDokument,
        ) ?: throw RuntimeException("Failed to request PDF - Innkalling Behandler")
        is BehandlerEndring.EksisterendeBehandler -> pdfGenClient.pdfEndringTidSted(
            callId = callId,
            mottakerNavn = behandlerEndring.behandler.behandlerNavn,
            pdfContent = behandlerEndring.dto.moteDokument,
        ) ?: throw RuntimeException("Failed to request PDF - Endring Behandler")
    }

    private suspend fun lagreOgSendBehandlerVarsel(
        connection: Connection,
        dialogmote: Dialogmote,
        behandlerVarsel: BehandlerVarsel,
        motetidspunkt: LocalDateTime,
        token: String,
        callId: String,
    ) {
        val behandlerEndring = behandlerVarsel.endring
        val pdf = behandlerVarsel.pdf
        val dto = behandlerEndring.dto
        val behandlerId: Int
        val behandlerRef: String
        val varselType: MotedeltakerVarselType
        val varselParentId: String?
        val varselInnkallingUuid: UUID?
        when (behandlerEndring) {
            is BehandlerEndring.NyBehandler -> {
                behandlerId = connection.createMotedeltakerBehandler(
                    commit = false,
                    moteId = dialogmote.id,
                    newDialogmotedeltakerBehandler = behandlerEndring.deltaker.toNewDialogmotedeltakerBehandler(
                        fritekst = behandlerEndring.fritekst,
                    ),
                ).first
                behandlerRef = behandlerEndring.deltaker.behandlerRef
                varselType = MotedeltakerVarselType.INNKALT
                varselParentId = null
                varselInnkallingUuid = null
            }
            is BehandlerEndring.EksisterendeBehandler -> {
                val behandler = behandlerEndring.behandler
                behandlerId = behandler.id
                behandlerRef = behandler.behandlerRef
                varselType = MotedeltakerVarselType.ENDRET
                varselParentId = behandler.findParentVarselId()
                varselInnkallingUuid = behandler.findInnkallingVarselUuid()
            }
            is BehandlerEndring.ErstattetBehandler -> {
                connection.updateMotedeltakerBehandler(
                    deltakerId = behandlerEndring.gammelBehandler.id,
                    deltatt = false,
                    mottarReferat = false,
                )
                lagreOgSendGammelBehandlerAvlysning(
                    connection = connection,
                    arbeidstakerPersonIdent = dialogmote.arbeidstaker.personident,
                    behandlerEndring = behandlerEndring,
                    pdf = requireNotNull(behandlerVarsel.avlysningsPdf),
                    motetidspunkt = motetidspunkt,
                    token = token,
                    callId = callId,
                )
                behandlerId = connection.createMotedeltakerBehandler(
                    commit = false,
                    moteId = dialogmote.id,
                    newDialogmotedeltakerBehandler = behandlerEndring.deltaker.toNewDialogmotedeltakerBehandler(
                        fritekst = behandlerEndring.fritekst,
                    ),
                ).first
                behandlerRef = behandlerEndring.deltaker.behandlerRef
                varselType = MotedeltakerVarselType.INNKALT
                varselParentId = null
                varselInnkallingUuid = null
            }
        }

        val (pdfId, _) = pdfRepository.createPdf(
            connection = connection,
            commit = false,
            pdf = pdf,
        )
        val (_, varselUuid) = connection.createMotedeltakerVarselBehandler(
            commit = false,
            motedeltakerBehandlerId = behandlerId,
            status = "OK",
            varselType = varselType,
            pdfId = pdfId,
            fritekst = behandlerEndring.fritekst,
            document = dto.moteDokument,
        )
        if (!motetidspunkt.isBefore(LocalDateTime.now())) {
            varselService.sendBehandlerVarsel(
                behandlerRef = behandlerRef,
                arbeidstakerPersonIdent = dialogmote.arbeidstaker.personident,
                document = dto.moteDokument,
                pdf = pdf,
                varselType = varselType,
                varselUuid = varselUuid,
                varselParentId = varselParentId,
                varselInnkallingUuid = varselInnkallingUuid,
                token = token,
                callId = callId,
            )
        }
    }

    private suspend fun lagreOgSendGammelBehandlerAvlysning(
        connection: Connection,
        arbeidstakerPersonIdent: Personident,
        behandlerEndring: BehandlerEndring.ErstattetBehandler,
        pdf: ByteArray,
        motetidspunkt: LocalDateTime,
        token: String,
        callId: String,
    ) {
        val gammelBehandler = behandlerEndring.gammelBehandler
        val (pdfId, _) = pdfRepository.createPdf(
            connection = connection,
            commit = false,
            pdf = pdf,
        )
        val (_, varselUuid) = connection.createMotedeltakerVarselBehandler(
            commit = false,
            motedeltakerBehandlerId = gammelBehandler.id,
            status = "OK",
            varselType = MotedeltakerVarselType.AVLYST,
            pdfId = pdfId,
            fritekst = behandlerEndring.avlysning.begrunnelse,
            document = behandlerEndring.avlysning.avlysning,
        )
        if (!motetidspunkt.isBefore(LocalDateTime.now())) {
            varselService.sendBehandlerVarsel(
                behandlerRef = gammelBehandler.behandlerRef,
                arbeidstakerPersonIdent = arbeidstakerPersonIdent,
                document = behandlerEndring.avlysning.avlysning,
                pdf = pdf,
                varselType = MotedeltakerVarselType.AVLYST,
                varselUuid = varselUuid,
                varselParentId = gammelBehandler.findParentVarselId(),
                varselInnkallingUuid = gammelBehandler.findInnkallingVarselUuid(),
                token = token,
                callId = callId,
            )
        }
    }

    private suspend fun createAndSendVarsel(
        connection: Connection,
        dialogmoteId: Int,
        arbeidstakerId: Int,
        arbeidsgiverId: Int,
        behandlerId: Int?,
        behandlerRef: String?,
        behandlerParentVarselId: String?,
        behandlerInnkallingUuid: UUID?,
        arbeidstakerPersonIdent: Personident,
        arbeidstakernavn: String,
        pdfArbeidstaker: ByteArray,
        pdfArbeidsgiver: ByteArray,
        pdfBehandler: ByteArray?,
        narmesteLeder: NarmesteLederRelasjonDTO?,
        varselType: MotedeltakerVarselType,
        fritekstArbeidstaker: String = "",
        fritekstArbeidsgiver: String = "",
        fritekstBehandler: String = "",
        documentArbeidstaker: List<DocumentComponentDTO> = emptyList(),
        documentArbeidsgiver: List<DocumentComponentDTO> = emptyList(),
        documentBehandler: List<DocumentComponentDTO> = emptyList(),
        motetidspunkt: LocalDateTime,
        digitalArbeidstakerVarsling: Boolean,
        virksomhetsnummer: Virksomhetsnummer,
        token: String,
        callId: String,
    ) {
        val (pdfArbeidstakerId, _) = pdfRepository.createPdf(
            connection = connection,
            commit = false,
            pdf = pdfArbeidstaker,
        )
        val (pdfArbeidsgiverId, _) = pdfRepository.createPdf(
            connection = connection,
            commit = false,
            pdf = pdfArbeidsgiver,
        )
        val (_, varselArbeidstakerId) = connection.createMotedeltakerVarselArbeidstaker(
            commit = false,
            motedeltakerArbeidstakerId = arbeidstakerId,
            status = "OK",
            varselType = varselType,
            digitalt = digitalArbeidstakerVarsling,
            pdfId = pdfArbeidstakerId,
            fritekst = fritekstArbeidstaker,
            document = documentArbeidstaker,
        )
        val (_, virksomhetsbrevId) = connection.createMotedeltakerVarselArbeidsgiver(
            commit = false,
            motedeltakerArbeidsgiverId = arbeidsgiverId,
            status = "OK",
            varselType = varselType,
            pdfId = pdfArbeidsgiverId,
            fritekst = fritekstArbeidsgiver,
            sendAltinn = narmesteLeder == null,
            document = documentArbeidsgiver,
            mottakerNavn = narmesteLeder?.narmesteLederNavn ?: narmesteLeder?.virksomhetsnavn,
        )
        val behandlerVarselIdPair = behandlerId?.let {
            val (pdfBehandlerId, _) = pdfRepository.createPdf(
                connection = connection,
                commit = false,
                pdf = pdfBehandler!!,
            )
            connection.createMotedeltakerVarselBehandler(
                commit = false,
                motedeltakerBehandlerId = it,
                status = "OK",
                varselType = varselType,
                pdfId = pdfBehandlerId,
                fritekst = fritekstBehandler,
                document = documentBehandler,
            )
        }

        val now = LocalDateTime.now()
        val isDialogmoteTidPassed = motetidspunkt.isBefore(now)

        if (!isDialogmoteTidPassed) {
            varselService.sendVarsel(
                dialogmoteId = dialogmoteId,
                varselType = varselType,
                isDigitalVarselEnabledForArbeidstaker = digitalArbeidstakerVarsling,
                arbeidstakerPersonIdent = arbeidstakerPersonIdent,
                arbeidstakernavn = arbeidstakernavn,
                arbeidstakerbrevId = varselArbeidstakerId,
                narmesteLeder = narmesteLeder,
                virksomhetsbrevId = virksomhetsbrevId,
                virksomhetsPdf = pdfArbeidsgiver,
                virksomhetsnummer = virksomhetsnummer,
                behandlerId = behandlerId,
                behandlerRef = behandlerRef,
                behandlerDocument = documentBehandler,
                behandlerPdf = pdfBehandler,
                behandlerbrevId = behandlerVarselIdPair?.second,
                behandlerbrevParentId = behandlerParentVarselId,
                behandlerInnkallingUuid = behandlerInnkallingUuid,
                motetidspunkt = motetidspunkt,
                token = token,
                callId = callId,
            )
        }
    }

    suspend fun tildelMoter(veilederIdent: String, dialogmoter: List<Dialogmote>) {
        transactionManager.run { transaction ->
            dialogmoter.forEach { dialogmote ->
                transaction.connection.updateMoteTildeltVeileder(
                    commit = false,
                    moteId = dialogmote.id,
                    veilederId = veilederIdent
                )
            }
        }
    }

    suspend fun mellomlagreReferat(
        dialogmote: Dialogmote,
        opprettetAv: String,
        referat: NewReferatDTO,
    ) {
        if (dialogmote.status == Dialogmote.Status.AVLYST) {
            throw ConflictException("Failed to mellomlagre referat Dialogmote, already Avlyst")
        }

        transactionManager.run { transaction ->
            if (dialogmote.tildeltVeilederIdent != opprettetAv) {
                transaction.connection.updateMoteTildeltVeileder(
                    commit = false,
                    moteId = dialogmote.id,
                    veilederId = opprettetAv,
                )
            }
            val newReferat = referat.toNewReferat(
                moteId = dialogmote.id,
                ferdigstilt = false,
            )
            val existingReferat = dialogmote.referatList.firstOrNull()
            if (existingReferat == null || existingReferat.ferdigstilt) {
                transaction.connection.createNewReferat(
                    commit = false,
                    newReferat = newReferat,
                    pdfId = null,
                    digitalt = true,
                    sendAltinn = false,
                )
            } else {
                transaction.connection.updateReferat(
                    commit = false,
                    referat = existingReferat,
                    newReferat = newReferat,
                    pdfId = null,
                    digitalt = true,
                    sendAltinn = false,
                )
            }

            if (dialogmote.behandler != null) {
                transaction.connection.updateMotedeltakerBehandler(
                    deltakerId = dialogmote.behandler.id,
                    deltatt = referat.behandlerDeltatt ?: true,
                    mottarReferat = referat.behandlerMottarReferat ?: true,
                )
            }
        }
    }

    suspend fun ferdigstillMote(
        callId: String,
        dialogmote: Dialogmote,
        opprettetAv: String,
        referat: NewReferatDTO,
        token: String,
    ) {
        val ferdigstiltDialogmote = dialogmote.ferdigstill()

        val narmesteLeder = narmesteLederClient.activeLeder(
            personident = ferdigstiltDialogmote.arbeidstaker.personident,
            virksomhetsnummer = ferdigstiltDialogmote.arbeidsgiver.virksomhetsnummer,
            callId = callId,
            token = token,
        )

        val arbeidstakernavn = pdlClient.navn(ferdigstiltDialogmote.arbeidstaker.personident)

        val pdfReferat = pdfGenClient.pdfReferat(
            callId = callId,
            pdfContent = referat.document,
        ) ?: throw RuntimeException("Failed to request PDF - Referat")

        val digitalVarsling = isDigitalVarselEnabled(
            personident = ferdigstiltDialogmote.arbeidstaker.personident,
            token = token,
            callId = callId,
        )

        transactionManager.run { transaction ->
            if (ferdigstiltDialogmote.tildeltVeilederIdent != opprettetAv) {
                transaction.connection.updateMoteTildeltVeileder(
                    commit = false,
                    moteId = ferdigstiltDialogmote.id,
                    veilederId = opprettetAv,
                )
            }
            dialogmotestatusService.updateMoteStatus(
                callId = callId,
                connection = transaction.connection,
                dialogmote = ferdigstiltDialogmote,
                newDialogmoteStatus = Dialogmote.Status.FERDIGSTILT,
                opprettetAv = opprettetAv,
                token = token,
            )
            val (pdfId, _) = pdfRepository.createPdf(
                connection = transaction.connection,
                commit = false,
                pdf = pdfReferat,
            )
            val newReferat = referat.toNewReferat(
                moteId = ferdigstiltDialogmote.id,
                ferdigstilt = true,
            )
            val (_, referatUuid) = if (ferdigstiltDialogmote.referatList.isEmpty()) {
                transaction.connection.createNewReferat(
                    commit = false,
                    newReferat = newReferat,
                    pdfId = pdfId,
                    digitalt = digitalVarsling,
                    sendAltinn = narmesteLeder == null,
                )
            } else {
                val existingReferat = ferdigstiltDialogmote.referatList.first()
                if (existingReferat.ferdigstilt) {
                    throw ConflictException("Failed to Ferdigstille referat for Dialogmote, referat already Ferdigstilt")
                }
                transaction.connection.updateReferat(
                    commit = false,
                    referat = existingReferat,
                    newReferat = newReferat,
                    pdfId = pdfId,
                    digitalt = digitalVarsling,
                    sendAltinn = narmesteLeder == null,
                )
            }
            ferdigstiltDialogmote.behandler?.let { behandler ->
                transaction.connection.updateMotedeltakerBehandler(
                    deltakerId = behandler.id,
                    deltatt = referat.behandlerDeltatt ?: true,
                    mottarReferat = referat.behandlerMottarReferat ?: true,
                )
            }

            dialogmotedeltakerService.slettBrukeroppgaverPaMote(
                dialogmote = dialogmote
            )
            varselService.sendVarsel(
                dialogmoteId = dialogmote.id,
                varselType = MotedeltakerVarselType.REFERAT,
                isDigitalVarselEnabledForArbeidstaker = digitalVarsling,
                arbeidstakerPersonIdent = dialogmote.arbeidstaker.personident,
                arbeidstakernavn = arbeidstakernavn,
                arbeidstakerbrevId = referatUuid,
                narmesteLeder = narmesteLeder,
                virksomhetsbrevId = referatUuid,
                virksomhetsPdf = pdfReferat,
                virksomhetsnummer = ferdigstiltDialogmote.arbeidsgiver.virksomhetsnummer,
                skalVarsleBehandler = referat.behandlerMottarReferat ?: true,
                behandlerId = ferdigstiltDialogmote.behandler?.id,
                behandlerRef = ferdigstiltDialogmote.behandler?.behandlerRef,
                behandlerDocument = referat.document,
                behandlerPdf = pdfReferat,
                behandlerbrevId = referatUuid,
                behandlerbrevParentId = ferdigstiltDialogmote.behandler?.findParentVarselId(),
                behandlerInnkallingUuid = ferdigstiltDialogmote.behandler?.findInnkallingVarselUuid(),
                motetidspunkt = dialogmote.sistMoteTidSted()?.tid,
                token = token,
                callId = callId,
            )
        }
    }

    suspend fun endreFerdigstiltReferat(
        callId: String,
        dialogmote: Dialogmote,
        opprettetAv: String,
        referat: NewReferatDTO,
        token: String,
    ) {
        val endretFerdigstiltReferatDialogmote = dialogmote.endreFerdigstiltReferat()

        val narmesteLeder = narmesteLederClient.activeLeder(
            personident = endretFerdigstiltReferatDialogmote.arbeidstaker.personident,
            virksomhetsnummer = endretFerdigstiltReferatDialogmote.arbeidsgiver.virksomhetsnummer,
            callId = callId,
            token = token,
        )

        val arbeidstakernavn = pdlClient.navn(endretFerdigstiltReferatDialogmote.arbeidstaker.personident)

        val pdfReferat = pdfGenClient.pdfReferat(
            callId = callId,
            pdfContent = referat.document,
        ) ?: throw RuntimeException("Failed to request PDF - Referat")

        val digitalVarsling = isDigitalVarselEnabled(
            personident = endretFerdigstiltReferatDialogmote.arbeidstaker.personident,
            token = token,
            callId = callId,
        )

        val newReferat = referat.toNewReferat(
            moteId = endretFerdigstiltReferatDialogmote.id,
            ferdigstilt = true,
        )
        val existingReferat = dialogmote.referatList.firstOrNull()
            ?: throw RuntimeException("Ferdigstilt mote ${dialogmote.id} does not have referat")

        transactionManager.run { transaction ->
            if (dialogmote.tildeltVeilederIdent != opprettetAv) {
                transaction.connection.updateMoteTildeltVeileder(
                    commit = false,
                    moteId = dialogmote.id,
                    veilederId = opprettetAv,
                )
            }
            val (pdfId, _) = pdfRepository.createPdf(
                connection = transaction.connection,
                commit = false,
                pdf = pdfReferat,
            )

            val (_, referatUuid) = if (existingReferat.ferdigstilt) {
                transaction.connection.createNewReferat(
                    commit = false,
                    newReferat = newReferat,
                    pdfId = pdfId,
                    digitalt = digitalVarsling,
                    sendAltinn = narmesteLeder == null,
                )
            } else {
                transaction.connection.updateReferat(
                    commit = false,
                    referat = existingReferat,
                    newReferat = newReferat,
                    pdfId = pdfId,
                    digitalt = digitalVarsling,
                    sendAltinn = narmesteLeder == null,
                )
            }
            val behandler = dialogmote.behandler
            if (behandler != null) {
                transaction.connection.updateMotedeltakerBehandler(
                    deltakerId = behandler.id,
                    deltatt = referat.behandlerDeltatt ?: true,
                    mottarReferat = referat.behandlerMottarReferat ?: true,
                )
            }

            varselService.sendVarsel(
                dialogmoteId = dialogmote.id,
                varselType = MotedeltakerVarselType.REFERAT,
                isDigitalVarselEnabledForArbeidstaker = digitalVarsling,
                arbeidstakerPersonIdent = dialogmote.arbeidstaker.personident,
                arbeidstakernavn = arbeidstakernavn,
                arbeidstakerbrevId = referatUuid,
                narmesteLeder = narmesteLeder,
                virksomhetsbrevId = referatUuid,
                virksomhetsPdf = pdfReferat,
                virksomhetsnummer = dialogmote.arbeidsgiver.virksomhetsnummer,
                skalVarsleBehandler = referat.behandlerMottarReferat ?: true,
                behandlerId = behandler?.id,
                behandlerRef = behandler?.behandlerRef,
                behandlerDocument = referat.document,
                behandlerPdf = pdfReferat,
                behandlerbrevId = referatUuid,
                behandlerbrevParentId = behandler?.findParentVarselId(),
                behandlerInnkallingUuid = behandler?.findInnkallingVarselUuid(),
                motetidspunkt = dialogmote.sistMoteTidSted()?.tid,
                token = token,
                callId = callId,
            )
        }
    }

    private fun getFerdigReferat(referatUUID: UUID): Referat? {
        val referat = moteRepository.getReferat(referatUUID)
        return if (referat?.ferdigstilt == true) referat else null
    }

    fun getArbeidstakerBrevFromUuid(
        brevUuid: UUID,
    ): ArbeidstakerBrev {
        val motedeltakerArbeidstakerVarsel = dialogmotedeltakerService.getDialogmoteDeltakerArbeidstakerVarselList(
            uuid = brevUuid
        ).firstOrNull()

        val ferdigreferat = getFerdigReferat(
            referatUUID = brevUuid
        )
        val noBrevFound = (motedeltakerArbeidstakerVarsel == null && ferdigreferat == null)
        if (noBrevFound) {
            throw IllegalArgumentException("No Brev found for arbeidstaker with uuid=$brevUuid")
        }
        return motedeltakerArbeidstakerVarsel ?: ferdigreferat!!
    }

    fun getNarmesteLederBrevFromUuid(brevUuid: UUID): NarmesteLederBrev {
        val moteDeltagerArbeidsgiverVarsel =
            dialogmotedeltakerService.getDialogmoteDeltakerArbeidsgiverVarselList(uuid = brevUuid).firstOrNull()

        val ferdigReferat = getFerdigReferat(
            referatUUID = brevUuid
        )
        val noBrevFound = (moteDeltagerArbeidsgiverVarsel == null && ferdigReferat == null)
        if (noBrevFound) {
            throw IllegalArgumentException("No Brev found for arbeidsgiver with uuid=$brevUuid")
        }

        return moteDeltagerArbeidsgiverVarsel ?: ferdigReferat!!
    }

    suspend fun generateBrevPdf(
        callId: String,
        brevUuid: UUID,
        varselType: MotedeltakerVarselType,
        document: List<DocumentComponentDTO>,
        datoSendt: LocalDateTime,
        mottakerNavn: String? = null,
        mottakerFodselsnummer: String? = null,
    ): ByteArray {
        check(document.isNotEmpty()) { "Cannot generate PDF for brev with uuid=$brevUuid: document is empty" }

        val pdf = when (varselType) {
            MotedeltakerVarselType.INNKALT -> pdfGenClient.pdfInnkalling(
                callId = callId,
                mottakerNavn = mottakerNavn,
                mottakerFodselsnummer = mottakerFodselsnummer,
                pdfContent = document,
                datoSendt = datoSendt,
            )
            MotedeltakerVarselType.AVLYST -> pdfGenClient.pdfAvlysning(
                callId = callId,
                mottakerNavn = mottakerNavn,
                mottakerFodselsnummer = mottakerFodselsnummer,
                pdfContent = document,
                datoSendt = datoSendt,
            )
            MotedeltakerVarselType.NYTT_TID_STED,
            MotedeltakerVarselType.ENDRET -> pdfGenClient.pdfEndringTidSted(
                callId = callId,
                mottakerNavn = mottakerNavn,
                mottakerFodselsnummer = mottakerFodselsnummer,
                pdfContent = document,
                datoSendt = datoSendt,
            )
            MotedeltakerVarselType.REFERAT -> pdfGenClient.pdfReferat(
                callId = callId,
                pdfContent = document,
                datoSendt = datoSendt,
            )
        }
        return pdf ?: throw RuntimeException("Failed to generate PDF for brev with uuid=$brevUuid")
    }

    // TODO: Remove when no arbeidsgiver varsler without mottakerNavn are accessible anymore
    suspend fun getStoredArbeidsgiverBrevPdf(
        callId: String,
        brev: DialogmotedeltakerArbeidsgiverVarsel,
    ): ByteArray {
        val storedPdf = pdfRepository.getPdf(brev.pdfId)
        log.info(
            "Serving stored PDF for arbeidsgiver brev without mottakerNavn: {}, {}, {}, {}, {}",
            StructuredArguments.keyValue("brevUuid", brev.uuid.toString()),
            StructuredArguments.keyValue("varselType", brev.varselType.name),
            StructuredArguments.keyValue("brevCreatedAt", brev.createdAt.toString()),
            StructuredArguments.keyValue("pdfCreatedAt", storedPdf.createdAt.toString()),
            callIdArgument(callId),
        )
        if (storedPdf.pdf.isEmpty()) {
            throw PdfGoneException("Stored PDF for arbeidsgiver brev with uuid=${brev.uuid} has been removed")
        }
        return storedPdf.pdf
    }

    private suspend fun isDigitalVarselEnabled(
        personident: Personident,
        token: String,
        callId: String,
    ): Boolean {
        return kontaktinformasjonClient.isDigitalVarselEnabled(
            personident = personident,
            token = token,
            callId = callId,
        )
    }

    fun publishNarmesteLederSvarVarselHendelse(
        brev: NarmesteLederBrev,
        narmesteLederSvar: DialogmoteSvarType,
        narmesteLederPersonIdent: Personident,
    ) {
        val dialogmoteDeltagerArbeidsgiver = dialogmotedeltakerService.getDialogmoteDeltakerArbeidsgiverById(
            motedeltakerArbeidsgiverId = brev.motedeltakerArbeidsgiverId,
        )
        val arbeidstakerPersonIdent = moteRepository.getMotedeltakerArbeidstaker(
            moteId = dialogmoteDeltagerArbeidsgiver.moteId,
        ).personident

        varselService.sendNarmesteLederSvarVarselHendelse(
            narmesteLederSvar = narmesteLederSvar,
            narmesteLederPersonIdent = narmesteLederPersonIdent,
            arbeidstakerPersonIdent = arbeidstakerPersonIdent,
            virksomhetsnummer = dialogmoteDeltagerArbeidsgiver.virksomhetsnummer,
        )
    }

    private sealed interface BehandlerEndring {
        data object IngenBehandler : BehandlerEndring

        sealed interface MedBehandler : BehandlerEndring {
            val dto: EndreMoteBegrunnelseBehandlerDTO
            val fritekst: String
        }

        data class EksisterendeBehandler(
            val behandler: DialogmotedeltakerBehandler,
            override val dto: EndreMoteBegrunnelseBehandlerDTO,
            override val fritekst: String,
        ) : MedBehandler

        data class NyBehandler(
            val deltaker: EndreMoteNyBehandlerDTO,
            override val dto: EndreMoteBegrunnelseBehandlerDTO,
        ) : MedBehandler {
            override val fritekst: String = dto.fritekst.orEmpty()
        }

        data class ErstattetBehandler(
            val gammelBehandler: DialogmotedeltakerBehandler,
            val deltaker: EndreMoteNyBehandlerDTO,
            val avlysning: AvlysningDTO,
            override val dto: EndreMoteBegrunnelseBehandlerDTO,
        ) : MedBehandler {
            override val fritekst: String = dto.fritekst.orEmpty()
        }

        companion object {
            fun from(
                currentBehandler: DialogmotedeltakerBehandler?,
                behandlerDTO: EndreMoteBegrunnelseBehandlerDTO?,
                avlysningTilGammelBehandler: AvlysningDTO?,
            ): BehandlerEndring {
                if (currentBehandler != null) {
                    requireNotNull(behandlerDTO) { "Failed to change dialogmote: missing behandler" }
                    val nyBehandler = behandlerDTO.deltaker
                    if (nyBehandler != null && nyBehandler.behandlerRef != currentBehandler.behandlerRef) {
                        return ErstattetBehandler(
                            gammelBehandler = currentBehandler,
                            deltaker = nyBehandler,
                            avlysning = requireNotNull(avlysningTilGammelBehandler) {
                                "Failed to change dialogmote: missing avlysning for existing behandler"
                            },
                            dto = behandlerDTO,
                        )
                    }
                    val fritekst = behandlerDTO.fritekst
                    require(!fritekst.isNullOrBlank()) { "Failed to change dialogmote: missing fritekst for behandler" }
                    return EksisterendeBehandler(behandler = currentBehandler, dto = behandlerDTO, fritekst = fritekst)
                }
                if (behandlerDTO == null) {
                    return IngenBehandler
                }
                val nyBehandler = requireNotNull(behandlerDTO.deltaker) { "Failed to add behandler: missing deltaker" }
                return NyBehandler(deltaker = nyBehandler, dto = behandlerDTO)
            }
        }
    }

    private class BehandlerVarsel(
        val endring: BehandlerEndring.MedBehandler,
        val pdf: ByteArray,
        val avlysningsPdf: ByteArray?,
    )
}
