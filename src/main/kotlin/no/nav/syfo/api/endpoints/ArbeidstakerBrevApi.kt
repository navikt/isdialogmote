package no.nav.syfo.api.endpoints

import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import no.nav.syfo.api.authentication.personident
import no.nav.syfo.api.callIdArgument
import no.nav.syfo.api.getCallId
import no.nav.syfo.domain.ArbeidstakerResponsDTO
import no.nav.syfo.domain.PdfContent
import no.nav.syfo.domain.dialogmote.ArbeidstakerBrev
import no.nav.syfo.domain.dialogmote.Dialogmote
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerArbeidstakerVarsel
import no.nav.syfo.domain.dialogmote.MotedeltakerVarselType
import no.nav.syfo.domain.dialogmote.Referat
import no.nav.syfo.infrastructure.client.pdl.PdlClient
import no.nav.syfo.domain.dialogmote.DialogmoteSvarType
import no.nav.syfo.domain.dialogmote.toArbeidstakerBrevDTOList
import no.nav.syfo.application.DialogmoteService
import no.nav.syfo.application.DialogmotedeltakerService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.time.LocalDateTime
import java.util.*

private val log: Logger = LoggerFactory.getLogger("no.nav.syfo")

const val arbeidstakerBrevApiPath = "/api/v2/arbeidstaker/brev"
const val arbeidstakerBrevApiBrevParam = "brevuuid"
const val arbeidstakerBrevApiLesPath = "/les"
const val arbeidstakerBrevApiResponsPath = "/respons"
const val arbeidstakerBrevApiPdfPath = "/pdf"

fun Route.registerArbeidstakerBrevApi(
    dialogmoteService: DialogmoteService,
    dialogmotedeltakerService: DialogmotedeltakerService,
    pdlClient: PdlClient,
) {
    route(arbeidstakerBrevApiPath) {
        get {
            val callId = getCallId()
            try {
                val requestPersonIdent = call.personident()
                    ?: throw IllegalArgumentException("No Personident found in token")
                val allPersonIdents = pdlClient.hentFolkeregisterIdenter(
                    personident = requestPersonIdent,
                    callId = callId,
                )
                val arbeidstakerBrevDTOList = allPersonIdents.flatMap { personident ->
                    dialogmoteService.getDialogmoteList(
                        personident = personident,
                    ).filter { dialogmote ->
                        dialogmote.status != Dialogmote.Status.LUKKET
                    }.toArbeidstakerBrevDTOList()
                }
                call.respond(arbeidstakerBrevDTOList)
            } catch (e: IllegalArgumentException) {
                val illegalArgumentMessage = "Could not retrieve list of brev"
                log.warn("$illegalArgumentMessage: {}, {}", e.message, callIdArgument(callId))
                call.respond(HttpStatusCode.BadRequest, e.message ?: illegalArgumentMessage)
            }
        }

        get("/{$arbeidstakerBrevApiBrevParam}$arbeidstakerBrevApiPdfPath") {
            val callId = getCallId()
            try {
                val requestPersonIdent = call.personident()
                    ?: throw IllegalArgumentException("No Personident found in token")
                val allPersonIdents = pdlClient.hentFolkeregisterIdenter(
                    personident = requestPersonIdent,
                    callId = callId,
                )

                val brevUuid = UUID.fromString(call.parameters[arbeidstakerBrevApiBrevParam])

                val brev = dialogmoteService.getArbeidstakerBrevFromUuid(brevUuid)

                val motedeltakerArbeidstaker = dialogmotedeltakerService.getDialogmoteDeltakerArbeidstakerById(
                    moteDeltakerArbeidstakerId = brev.motedeltakerArbeidstakerId
                )

                val hasAccessToBrev = allPersonIdents.contains(motedeltakerArbeidstaker.personident)
                if (hasAccessToBrev) {
                    val (varselType, datoSendt) = brev.varselTypeAndDatoSendt()
                    val isReferat = varselType == MotedeltakerVarselType.REFERAT
                    val pdf = dialogmoteService.generateBrevPdf(
                        callId = callId,
                        brevUuid = brevUuid,
                        varselType = varselType,
                        document = brev.document,
                        datoSendt = datoSendt,
                        mottakerNavn = if (isReferat) null else pdlClient.navn(motedeltakerArbeidstaker.personident),
                        mottakerFodselsnummer = if (isReferat) null else motedeltakerArbeidstaker.personident.value,
                    )
                    call.respond(PdfContent(pdf))
                } else {
                    val accessDeniedMessage = "Denied access to pdf for brev with uuid $brevUuid"
                    log.warn("$accessDeniedMessage, {}", callIdArgument(callId))
                    call.respond(HttpStatusCode.Forbidden, accessDeniedMessage)
                }
            } catch (e: IllegalArgumentException) {
                val illegalArgumentMessage = "Could not get pdf for brev with uuid"
                log.warn("$illegalArgumentMessage: {}, {}", e.message, callIdArgument(callId))
                call.respond(HttpStatusCode.BadRequest, e.message ?: illegalArgumentMessage)
            }
        }

        post("/{$arbeidstakerBrevApiBrevParam}$arbeidstakerBrevApiLesPath") {
            val callId = getCallId()
            try {
                val requestPersonIdent = call.personident()
                    ?: throw IllegalArgumentException("No Personident found in token")

                val allPersonIdents = pdlClient.hentFolkeregisterIdenter(
                    personident = requestPersonIdent,
                    callId = callId,
                )

                val brevUuid = UUID.fromString(call.parameters[arbeidstakerBrevApiBrevParam])

                val brev = dialogmoteService.getArbeidstakerBrevFromUuid(brevUuid)

                val motedeltakerArbeidstaker = dialogmotedeltakerService.getDialogmoteDeltakerArbeidstakerById(
                    moteDeltakerArbeidstakerId = brev.motedeltakerArbeidstakerId
                )

                val hasAccessToBrev = allPersonIdents.contains(motedeltakerArbeidstaker.personident)
                if (hasAccessToBrev) {
                    if (brev.lestDatoArbeidstaker == null) {
                        dialogmotedeltakerService.updateArbeidstakerBrevSettSomLest(
                            personident = requestPersonIdent,
                            brevUuid = brevUuid,
                        )
                    }
                    call.respond(HttpStatusCode.OK)
                } else {
                    val accessDeniedMessage = "Denied access to brev with uuid"
                    log.warn("$accessDeniedMessage, {}", callIdArgument(callId))
                    call.respond(HttpStatusCode.Forbidden, accessDeniedMessage)
                }
            } catch (e: IllegalArgumentException) {
                val illegalArgumentMessage = "Could not set brev with uuid as lest"
                log.warn("$illegalArgumentMessage: {}, {}", e.message, callIdArgument(callId))
                call.respond(HttpStatusCode.BadRequest, e.message ?: illegalArgumentMessage)
            }
        }

        post("/{$arbeidstakerBrevApiBrevParam}$arbeidstakerBrevApiResponsPath") {
            val callId = getCallId()
            try {
                val requestPersonIdent = call.personident()
                    ?: throw IllegalArgumentException("No Personident found in token")
                val allPersonIdents = pdlClient.hentFolkeregisterIdenter(
                    personident = requestPersonIdent,
                    callId = callId,
                )
                val brevUuid = UUID.fromString(call.parameters[arbeidstakerBrevApiBrevParam])
                val responsDTO = call.receive<ArbeidstakerResponsDTO>()

                val brev = dialogmoteService.getArbeidstakerBrevFromUuid(brevUuid)

                val motedeltakerArbeidstaker = dialogmotedeltakerService.getDialogmoteDeltakerArbeidstakerById(
                    moteDeltakerArbeidstakerId = brev.motedeltakerArbeidstakerId
                )

                val hasAccessToBrev = allPersonIdents.contains(motedeltakerArbeidstaker.personident)
                if (hasAccessToBrev) {
                    val updated = dialogmotedeltakerService.updateArbeidstakerBrevWithRespons(
                        brevUuid = brevUuid,
                        svarType = DialogmoteSvarType.valueOf(responsDTO.svarType),
                        svarTekst = responsDTO.svarTekst,
                    )
                    if (updated) {
                        call.respond(HttpStatusCode.OK)
                    } else {
                        throw IllegalArgumentException("Response already stored")
                    }
                } else {
                    val accessDeniedMessage = "Denied access to brev with uuid"
                    log.warn("$accessDeniedMessage, {}", callIdArgument(callId))
                    call.respond(HttpStatusCode.Forbidden, accessDeniedMessage)
                }
            } catch (e: IllegalArgumentException) {
                val illegalArgumentMessage = "Could not store response for brev with uuid"
                log.warn("$illegalArgumentMessage: {}, {}", e.message, callIdArgument(callId))
                call.respond(HttpStatusCode.BadRequest, e.message ?: illegalArgumentMessage)
            }
        }
    }
}

private fun ArbeidstakerBrev.varselTypeAndDatoSendt(): Pair<MotedeltakerVarselType, LocalDateTime> =
    when (this) {
        is DialogmotedeltakerArbeidstakerVarsel -> varselType to createdAt
        is Referat -> MotedeltakerVarselType.REFERAT to updatedAt
        else -> throw IllegalStateException("Unsupported ArbeidstakerBrev type: ${this::class.simpleName}")
    }
