package no.nav.syfo.api.endpoints

import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import no.nav.syfo.api.*
import no.nav.syfo.api.authentication.personident
import no.nav.syfo.application.DialogmoteService
import no.nav.syfo.application.DialogmotedeltakerService
import no.nav.syfo.application.NarmesteLederAccessService
import no.nav.syfo.domain.NarmesteLederResponsDTO
import no.nav.syfo.domain.PdfContent
import no.nav.syfo.domain.Personident
import no.nav.syfo.domain.dialogmote.Dialogmote
import no.nav.syfo.domain.dialogmote.DialogmoteSvarType
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerArbeidsgiverVarsel
import no.nav.syfo.domain.dialogmote.MotedeltakerVarselType
import no.nav.syfo.domain.dialogmote.NarmesteLederBrev
import no.nav.syfo.domain.dialogmote.Referat
import no.nav.syfo.domain.dialogmote.toNarmesteLederBrevDTOList
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.time.LocalDateTime
import java.util.*

private val log: Logger = LoggerFactory.getLogger("no.nav.syfo")

const val narmesteLederBrevApiBasePath = "/api/v2/narmesteleder/brev"
const val narmesteLederBrevApiLesPath = "/les"
const val narmesteLederBrevApiPdfPath = "/pdf"
const val narmesteLederBrevApiResponsPath = "/respons"
const val narmesteLederBrevApiBrevParam = "brevuuid"

fun Route.registerNarmestelederBrevApi(
    dialogmoteService: DialogmoteService,
    dialogmotedeltakerService: DialogmotedeltakerService,
    narmesteLederAccessService: NarmesteLederAccessService,
) {
    route(narmesteLederBrevApiBasePath) {
        get {
            val callId = getCallId()
            try {
                val token = this.getBearerHeader()
                    ?: throw IllegalArgumentException("No token found")
                val narmesteLederPersonIdent = call.personident()
                    ?: throw IllegalArgumentException("No Personident found in token")

                val arbeidstakerPersonIdent = getPersonIdentHeader()?.let { Personident(it) }
                    ?: throw IllegalArgumentException("No $NAV_PERSONIDENT_HEADER provided in request header")

                val moteList = dialogmoteService.getDialogmoteList(personident = arbeidstakerPersonIdent)
                    .filter { dialogmote ->
                        dialogmote.status != Dialogmote.Status.LUKKET
                    }

                val narmesteLederMoter = narmesteLederAccessService.filterMoterByNarmesteLederAccess(
                    arbeidstakerPersonIdent = arbeidstakerPersonIdent,
                    callId = callId,
                    moteList = moteList,
                    narmesteLederPersonIdent = narmesteLederPersonIdent,
                    tokenx = token,
                )

                val removedExpiredBrev = narmesteLederAccessService.removeExpiredBrevInDialogmoter(
                    moteList = narmesteLederMoter,
                    narmesteLederPersonIdentNumber = narmesteLederPersonIdent,
                    arbeidstakerPersonIdentNumber = arbeidstakerPersonIdent,
                    tokenx = token,
                    callId = callId
                )

                call.respond(removedExpiredBrev.toNarmesteLederBrevDTOList())
            } catch (e: IllegalArgumentException) {
                val illegalArgumentMessage = "Could not retrieve BrevList"
                log.warn("$illegalArgumentMessage: {}, {}", e.message, callIdArgument(callId))
                call.respond(HttpStatusCode.BadRequest, e.message ?: illegalArgumentMessage)
            }
        }
        get("/{$narmesteLederBrevApiBrevParam}$narmesteLederBrevApiPdfPath") {
            val callId = getCallId()

            try {
                val token = this.getBearerHeader()
                    ?: throw IllegalArgumentException("No token found")
                val narmesteLederPersonIdent = call.personident()
                    ?: throw IllegalArgumentException("No Personident found in token")

                val brevUuid = UUID.fromString(call.parameters[narmesteLederBrevApiBrevParam])

                val brev = dialogmoteService.getNarmesteLederBrevFromUuid(brevUuid)

                val hasAccessToBrev = narmesteLederAccessService.hasAccessToBrev(
                    brev = brev,
                    callId = callId,
                    tokenx = token,
                    narmesteLederPersonIdent = narmesteLederPersonIdent,
                )

                val isBrevExpired = narmesteLederAccessService.isBrevExpired(
                    brev = brev,
                    callId = callId,
                    tokenx = token,
                    narmesteLederPersonIdentNumber = narmesteLederPersonIdent
                )

                if (hasAccessToBrev && !isBrevExpired) {
                    val pdf = if (brev is DialogmotedeltakerArbeidsgiverVarsel && brev.mottakerNavn == null) {
                        dialogmoteService.getStoredArbeidsgiverBrevPdf(callId = callId, brev = brev)
                    } else {
                        val (varselType, datoSendt) = brev.varselTypeAndDatoSendt()
                        dialogmoteService.generateBrevPdf(
                            callId = callId,
                            brevUuid = brevUuid,
                            varselType = varselType,
                            document = brev.document,
                            datoSendt = datoSendt,
                            mottakerNavn = (brev as? DialogmotedeltakerArbeidsgiverVarsel)?.mottakerNavn,
                        )
                    }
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
        post("/{$narmesteLederBrevApiBrevParam}$narmesteLederBrevApiLesPath") {
            val callId = getCallId()
            try {
                val token = this.getBearerHeader()
                    ?: throw IllegalArgumentException("No token found")
                val narmesteLederPersonIdent = call.personident()
                    ?: throw IllegalArgumentException("No Personident found in token")

                val brevUuid = UUID.fromString(call.parameters[narmesteLederBrevApiBrevParam])

                val brev = dialogmoteService.getNarmesteLederBrevFromUuid(brevUuid)

                val hasAccessToBrev = narmesteLederAccessService.hasAccessToBrev(
                    brev = brev,
                    callId = callId,
                    tokenx = token,
                    narmesteLederPersonIdent = narmesteLederPersonIdent,
                )

                if (hasAccessToBrev) {
                    if (brev.lestDatoArbeidsgiver == null) {
                        dialogmotedeltakerService.updateArbeidsgiverBrevSettSomLest(brevUuid)
                    }
                    call.respond(HttpStatusCode.OK)
                } else {
                    val accessDeniedMessage = "Denied access to brev with uuid"
                    log.warn("$accessDeniedMessage, {}", callIdArgument(callId))
                    call.respond(HttpStatusCode.Forbidden, accessDeniedMessage)
                }
            } catch (e: IllegalArgumentException) {
                val illegalArgumentMessage = "Could not set brev with uuid as lest"
                log.warn(
                    "$illegalArgumentMessage: {}, {}",
                    e.message,
                    callIdArgument(callId)
                )
                call.respond(HttpStatusCode.BadRequest, e.message ?: illegalArgumentMessage)
            }
        }
        post("/{$narmesteLederBrevApiBrevParam}$narmesteLederBrevApiResponsPath") {
            val callId = getCallId()
            try {
                val token = this.getBearerHeader()
                    ?: throw IllegalArgumentException("No token found")
                val narmesteLederPersonIdent = call.personident()
                    ?: throw IllegalArgumentException("No Personident found in token")
                val brevUuid = UUID.fromString(call.parameters[narmesteLederBrevApiBrevParam])
                val responsDTO = call.receive<NarmesteLederResponsDTO>() // TODO: bytt navn, dette er en post request (med et svar i)

                val brev = dialogmoteService.getNarmesteLederBrevFromUuid(brevUuid)

                val hasAccessToBrev = narmesteLederAccessService.hasAccessToBrev(
                    brev = brev,
                    callId = callId,
                    tokenx = token,
                    narmesteLederPersonIdent = narmesteLederPersonIdent,
                )
                if (hasAccessToBrev) {
                    val narmesteLederSvar = DialogmoteSvarType.valueOf(responsDTO.svarType)
                    val updated = dialogmotedeltakerService.updateArbeidsgiverBrevWithRespons(
                        brevUuid = brevUuid,
                        svarType = narmesteLederSvar,
                        svarTekst = responsDTO.svarTekst,
                    )
                    if (updated) {
                        dialogmoteService.publishNarmesteLederSvarVarselHendelse(
                            brev = brev,
                            narmesteLederSvar = narmesteLederSvar,
                            narmesteLederPersonIdent = narmesteLederPersonIdent,
                        )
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

private fun NarmesteLederBrev.varselTypeAndDatoSendt(): Pair<MotedeltakerVarselType, LocalDateTime> =
    when (this) {
        is DialogmotedeltakerArbeidsgiverVarsel -> varselType to createdAt
        is Referat -> MotedeltakerVarselType.REFERAT to updatedAt
        else -> throw IllegalStateException("Unsupported NarmesteLederBrev type: ${this::class.simpleName}")
    }
