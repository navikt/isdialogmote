package no.nav.syfo.testhelper.generator

import no.nav.syfo.domain.Personident
import no.nav.syfo.domain.dialogmote.Dialogmote
import no.nav.syfo.domain.dialogmote.DialogmoteSvarType
import no.nav.syfo.domain.dialogmote.DialogmoteTidSted
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerArbeidsgiver
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerArbeidsgiverVarsel
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerArbeidstaker
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerType
import no.nav.syfo.domain.dialogmote.MotedeltakerVarselType
import no.nav.syfo.domain.dialogmote.NewDialogmote
import no.nav.syfo.domain.dialogmote.NewDialogmoteTidSted
import no.nav.syfo.domain.dialogmote.NewDialogmotedeltakerArbeidsgiver
import no.nav.syfo.domain.dialogmote.NewDialogmotedeltakerArbeidstaker
import no.nav.syfo.domain.dialogmote.NewDialogmotedeltakerBehandler
import no.nav.syfo.domain.dialogmote.Referat
import no.nav.syfo.testhelper.UserConstants
import no.nav.syfo.testhelper.UserConstants.VIRKSOMHETSNUMMER_HAS_NARMESTELEDER
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.*

val DIALOGMOTE_TIDSPUNKT_FIXTURE = LocalDateTime.now().plusDays(30L).truncatedTo(ChronoUnit.SECONDS)

fun generateNewDialogmoteTidSted() = NewDialogmoteTidSted(
    sted = "This is a very lang text that has a lot of characters and describes where the meeting will take place.",
    tid = DIALOGMOTE_TIDSPUNKT_FIXTURE,
    videoLink = "https://meet.google.com/xyz"
)

fun generateMotedeltakerArbeidstaker(
    personident: Personident,
) = NewDialogmotedeltakerArbeidstaker(
    personident = personident,
    fritekstInnkalling = "Ipsum lorum arbeidstaker"
)

fun generateMotedeltakerArbeidsgiver() = NewDialogmotedeltakerArbeidsgiver(
    virksomhetsnummer = VIRKSOMHETSNUMMER_HAS_NARMESTELEDER,
    fritekstInnkalling = "Ipsum lorum arbeidsgiver"
)

fun generateMotedeltakerBehandler() = NewDialogmotedeltakerBehandler(
    personident = UserConstants.BEHANDLER_FNR,
    behandlerRef = "1234",
    behandlerNavn = UserConstants.BEHANDLER_NAVN,
    behandlerKontor = UserConstants.BEHANDLER_KONTOR,
)

fun generateNewDialogmote(
    personident: Personident,
    status: Dialogmote.Status = Dialogmote.Status.INNKALT,
): NewDialogmote = NewDialogmote(
    status = status,
    opprettetAv = UserConstants.VEILEDER_IDENT,
    tildeltVeilederIdent = UserConstants.VEILEDER_IDENT,
    tildeltEnhet = UserConstants.ENHET_NR.value,
    arbeidstaker = generateMotedeltakerArbeidstaker(personident),
    arbeidsgiver = generateMotedeltakerArbeidsgiver(),
    tidSted = generateNewDialogmoteTidSted()
)

fun generateNewDialogmoteWithBehandler(
    personident: Personident,
    status: Dialogmote.Status = Dialogmote.Status.INNKALT,
): NewDialogmote = NewDialogmote(
    status = status,
    opprettetAv = UserConstants.VEILEDER_IDENT,
    tildeltVeilederIdent = UserConstants.VEILEDER_IDENT,
    tildeltEnhet = UserConstants.ENHET_NR.value,
    arbeidstaker = generateMotedeltakerArbeidstaker(personident),
    arbeidsgiver = generateMotedeltakerArbeidsgiver(),
    tidSted = generateNewDialogmoteTidSted(),
    behandler = generateMotedeltakerBehandler()
)

fun generateDialogmotedeltakerArbeidsgiver() = DialogmotedeltakerArbeidsgiver(
    id = 1,
    uuid = UUID.randomUUID(),
    createdAt = LocalDateTime.now().minusMonths(6L),
    updatedAt = LocalDateTime.now().minusMonths(6L),
    moteId = 1,
    virksomhetsnummer = VIRKSOMHETSNUMMER_HAS_NARMESTELEDER,
    type = DialogmotedeltakerType.ARBEIDSGIVER,
    varselList = listOf(
        DialogmotedeltakerArbeidsgiverVarsel(
            id = 1,
            uuid = UUID.randomUUID(),
            createdAt = LocalDateTime.now().minusMonths(6L),
            updatedAt = LocalDateTime.now().minusMonths(6L),
            motedeltakerArbeidsgiverId = 1,
            varselType = MotedeltakerVarselType.INNKALT,
            pdfId = 1,
            status = "status",
            lestDatoArbeidsgiver = null,
            fritekst = "tekst",
            document = emptyList(),
            mottakerNavn = null,
            svarType = DialogmoteSvarType.KOMMER,
            svarTekst = "tekst",
            svarTidspunkt = LocalDateTime.now().minusMonths(5L)
        ),
        DialogmotedeltakerArbeidsgiverVarsel(
            id = 1,
            uuid = UUID.randomUUID(),
            createdAt = LocalDateTime.now().minusMonths(3L),
            updatedAt = LocalDateTime.now().minusMonths(3L),
            motedeltakerArbeidsgiverId = 1,
            varselType = MotedeltakerVarselType.INNKALT,
            pdfId = 1,
            status = "status",
            lestDatoArbeidsgiver = null,
            fritekst = "tekst",
            document = emptyList(),
            mottakerNavn = null,
            svarType = DialogmoteSvarType.KOMMER,
            svarTekst = "tekst",
            svarTidspunkt = LocalDateTime.now().minusMonths(5L)
        )
    )
)

fun generateDialogmotedeltakerArbeidstaker() = DialogmotedeltakerArbeidstaker(
    id = 1,
    uuid = UUID.randomUUID(),
    createdAt = LocalDateTime.now().minusMonths(6L),
    updatedAt = LocalDateTime.now().minusMonths(6L),
    moteId = 1,
    personident = UserConstants.ARBEIDSTAKER_FNR,
    type = DialogmotedeltakerType.ARBEIDSTAKER,
    emptyList()
)

fun generateReferat(monthsPrior: Long) = Referat(
    id = 1,
    uuid = UUID.randomUUID(),
    createdAt = LocalDateTime.now().minusMonths(monthsPrior),
    updatedAt = LocalDateTime.now().minusMonths(monthsPrior),
    moteId = 1,
    motedeltakerArbeidstakerId = 1,
    motedeltakerArbeidsgiverId = 1,
    digitalt = true,
    situasjon = "situasjon",
    konklusjon = "konklusjon",
    arbeidstakerOppgave = "AToppgave",
    arbeidsgiverOppgave = "AGoppgave",
    veilederOppgave = null,
    behandlerOppgave = null,
    narmesteLederNavn = "NLnavn",
    document = emptyList(),
    pdfId = null,
    journalpostIdArbeidstaker = null,
    lestDatoArbeidstaker = null,
    lestDatoArbeidsgiver = null,
    andreDeltakere = emptyList(),
    brevBestillingsId = null,
    brevBestiltTidspunkt = null,
    ferdigstilt = true,
    begrunnelseEndring = null
)

fun generateDialogmote() = Dialogmote(
    id = 1,
    uuid = UUID.randomUUID(),
    createdAt = LocalDateTime.now().minusMonths(6L),
    updatedAt = LocalDateTime.now().minusMonths(6L),
    status = Dialogmote.Status.FERDIGSTILT,
    opprettetAv = "Z123456",
    tildeltVeilederIdent = "Z123456",
    tildeltEnhet = "3040",
    arbeidstaker = generateDialogmotedeltakerArbeidstaker(),
    arbeidsgiver = generateDialogmotedeltakerArbeidsgiver(),
    null,
    listOf(
        DialogmoteTidSted(
            id = 1,
            uuid = UUID.randomUUID(),
            createdAt = LocalDateTime.now().minusMonths(6L),
            updatedAt = LocalDateTime.now().minusMonths(6L),
            moteId = 1,
            sted = "sted",
            tid = LocalDateTime.now().plusDays(10L),
            videoLink = null
        ),
        DialogmoteTidSted(
            id = 1,
            uuid = UUID.randomUUID(),
            createdAt = LocalDateTime.now().minusMonths(3L),
            updatedAt = LocalDateTime.now().minusMonths(3L),
            moteId = 1,
            sted = "sted",
            tid = LocalDateTime.now().plusDays(10L),
            videoLink = null
        )
    ),
    listOf(
        generateReferat(6L),
        generateReferat(3L),
    )
)
