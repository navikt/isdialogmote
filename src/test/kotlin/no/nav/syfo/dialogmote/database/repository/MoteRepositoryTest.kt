package no.nav.syfo.dialogmote.database.repository

import no.nav.syfo.api.dto.toNewReferat
import no.nav.syfo.domain.dialogmote.Dialogmote
import no.nav.syfo.domain.dialogmote.DialogmoteSvarType
import no.nav.syfo.domain.dialogmote.MotedeltakerVarselType
import no.nav.syfo.infrastructure.database.createMotedeltakerBehandler
import no.nav.syfo.infrastructure.database.createNewDialogmoteWithReferences
import no.nav.syfo.infrastructure.database.createNewReferat
import no.nav.syfo.infrastructure.database.repository.MoteRepository
import no.nav.syfo.infrastructure.database.repository.MoteStatusEndretRepository
import no.nav.syfo.testhelper.ExternalMockEnvironment
import no.nav.syfo.testhelper.UserConstants
import no.nav.syfo.testhelper.createArbeidsgiverVarsel
import no.nav.syfo.testhelper.createArbeidstakerVarsel
import no.nav.syfo.testhelper.createBehandlerVarsel
import no.nav.syfo.testhelper.createBehandlerVarselSvar
import no.nav.syfo.testhelper.dropData
import no.nav.syfo.testhelper.generator.generateNewDialogmote
import no.nav.syfo.testhelper.generator.generateNewDialogmoteWithBehandler
import no.nav.syfo.testhelper.generator.generateNewReferatDTO
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDateTime
import java.util.*

class MoteRepositoryTest {

    private val externalMockEnvironment = ExternalMockEnvironment.getInstance()
    private val database = externalMockEnvironment.database
    private val moteRepository = MoteRepository(database = database)
    private val newDialogmote = generateNewDialogmote(UserConstants.ARBEIDSTAKER_FNR)
    private val newDialogmoteWithBehandler = generateNewDialogmoteWithBehandler(UserConstants.ARBEIDSTAKER_FNR)
    private val newDialogmoteNotBelongingToArbeidstaker = generateNewDialogmote(UserConstants.ARBEIDSTAKER_ANNEN_FNR)
    private val moteTilhorendeArbeidstaker = newDialogmote.arbeidstaker.personident
    private val otherArbeidstakerNoMoter = UserConstants.ARBEIDSTAKER_ANNEN_FNR

    @BeforeEach
    fun beforeEach() {
        database.dropData()
    }

    @Test
    fun `Successfully get mote with uuid`() {
        val createdDialogmote = database.connection.use { connection ->
            connection.createNewDialogmoteWithReferences(newDialogmote = newDialogmote)
            connection.createNewDialogmoteWithReferences(newDialogmoteNotBelongingToArbeidstaker)
        }

        val retrievedMote = moteRepository.getMote(createdDialogmote.dialogmoteIdPair.second)

        assertEquals(newDialogmote.opprettetAv, retrievedMote.opprettetAv)
        assertEquals(newDialogmote.status.name, retrievedMote.status.name)
        assertEquals(newDialogmote.tildeltEnhet, retrievedMote.tildeltEnhet)
        assertEquals(newDialogmote.tildeltVeilederIdent, retrievedMote.tildeltVeilederIdent)
    }

    @Test
    fun `Successfully get moter belonging to person with person ident`() {
        database.connection.use { connection ->
            connection.createNewDialogmoteWithReferences(newDialogmote = newDialogmote)
            connection.createNewDialogmoteWithReferences(newDialogmoteNotBelongingToArbeidstaker)
        }

        val retrievedMoter = moteRepository.getMoterForPersonident(moteTilhorendeArbeidstaker)

        assertEquals(1, retrievedMoter.size)
        assertEquals(newDialogmote.opprettetAv, retrievedMoter.first().opprettetAv)
        assertEquals(newDialogmote.status.name, retrievedMoter.first().status.name)
        assertEquals(newDialogmote.tildeltEnhet, retrievedMoter.first().tildeltEnhet)
        assertEquals(newDialogmote.tildeltVeilederIdent, retrievedMoter.first().tildeltVeilederIdent)
    }

    @Test
    fun `Returns empty list when no uuid exists`() {
        assertThrows<NoSuchElementException> {
            moteRepository.getMote(UUID.randomUUID())
        }
    }

    @Test
    fun `Returns empty list when person ident does not exist`() {
        val retrievedMote = moteRepository.getMoterForPersonident(otherArbeidstakerNoMoter)
        assertEquals(emptyList<Any>(), retrievedMote)
    }

    @Test
    fun `getMote returns Dialogmote with all domain objects populated`() {
        val createdDialogmote = database.connection.use { connection ->
            connection.createNewDialogmoteWithReferences(newDialogmote = newDialogmote)
        }

        val retrievedMote = moteRepository.getMote(createdDialogmote.dialogmoteIdPair.second)

        assertEquals(newDialogmote.arbeidstaker.personident, retrievedMote.arbeidstaker.personident)
        assertEquals(newDialogmote.arbeidsgiver.virksomhetsnummer, retrievedMote.arbeidsgiver.virksomhetsnummer)
        assertTrue(retrievedMote.tidStedList.isNotEmpty())
        assertEquals(newDialogmote.tidSted.sted, retrievedMote.tidStedList.first().sted)
        assertEquals(newDialogmote.tidSted.tid, retrievedMote.tidStedList.first().tid)
        assertEquals(emptyList<Any>(), retrievedMote.referatList)
        assertNull(retrievedMote.behandler)
    }

    @Test
    fun `getMote returns Dialogmote with behandler populated when mote has behandler`() {
        val createdDialogmote = database.connection.use { connection ->
            connection.createNewDialogmoteWithReferences(newDialogmote = newDialogmoteWithBehandler)
        }

        val retrievedMote = moteRepository.getMote(createdDialogmote.dialogmoteIdPair.second)

        assertNotNull(retrievedMote.behandler)
        assertEquals(newDialogmoteWithBehandler.behandler?.personident, retrievedMote.behandler?.personident)
        assertEquals(newDialogmoteWithBehandler.behandler?.behandlerNavn, retrievedMote.behandler?.behandlerNavn)
    }

    @Test
    fun `meeting lists return the same meeting details as individual lookups`() {
        val enhet = UserConstants.ENHET_NR
        val (unfinishedUuid, historicalUuid) = database.connection.use { connection ->
            val unfinished = connection.createNewDialogmoteWithReferences(newDialogmoteWithBehandler)
            val moteId = unfinished.dialogmoteIdPair.first
            val varselType = MotedeltakerVarselType.INNKALT
            connection.createArbeidstakerVarsel(UUID.randomUUID(), varselType, unfinished.motedeltakerArbeidstakerIdPair.first)
            connection.createArbeidsgiverVarsel(UUID.randomUUID(), varselType, unfinished.motedeltakerArbeidsgiverIdPair.first)
            connection.createBehandlerVarsel(UUID.randomUUID(), varselType, checkNotNull(unfinished.motedeltakerBehandlerIdPair).first)
            val (activeBehandlerId, _) = connection.createMotedeltakerBehandler(
                moteId = moteId,
                newDialogmotedeltakerBehandler = checkNotNull(newDialogmoteWithBehandler.behandler),
            )
            val activeVarselId = connection.createBehandlerVarsel(UUID.randomUUID(), varselType, activeBehandlerId)
            connection.createBehandlerVarselSvar(UUID.randomUUID(), activeVarselId, DialogmoteSvarType.KOMMER)

            val historical = connection.createNewDialogmoteWithReferences(
                newDialogmote.copy(status = Dialogmote.Status.FERDIGSTILT),
            )
            connection.createNewReferat(
                newReferat = generateNewReferatDTO().toNewReferat(moteId = historical.dialogmoteIdPair.first, ferdigstilt = true),
                pdfId = null,
                digitalt = true,
                sendAltinn = false,
            )
            unfinished.dialogmoteIdPair.second to historical.dialogmoteIdPair.second
        }

        val unfinished = moteRepository.getMote(unfinishedUuid)
        val historical = moteRepository.getMote(historicalUuid)
        assertEquals(listOf(historical, unfinished), moteRepository.getMoterForEnhet(enhet))
        assertEquals(listOf(unfinished), moteRepository.getUnfinishedMoterForEnhet(enhet))
        assertEquals(listOf(historical, unfinished), moteRepository.getMoterForPersonident(moteTilhorendeArbeidstaker))
        assertEquals(listOf(unfinished), moteRepository.getUnfinishedMoterForVeileder(unfinished.tildeltVeilederIdent))
    }

    @Test
    fun `outdated lookup returns meeting details only for old active meetings`() {
        val cutoff = LocalDateTime.of(2026, 1, 1, 12, 0)
        val statusRepository = MoteStatusEndretRepository(database)
        val oldMeeting = newDialogmoteWithBehandler.copy(tidSted = newDialogmoteWithBehandler.tidSted.copy(tid = cutoff.minusDays(2)))
        val expected = database.connection.use { connection ->
            listOf(
                oldMeeting,
                oldMeeting.copy(status = Dialogmote.Status.FERDIGSTILT),
                oldMeeting.copy(tidSted = oldMeeting.tidSted.copy(tid = cutoff.plusDays(2))),
            ).map { meeting ->
                val (id, uuid) = connection.createNewDialogmoteWithReferences(meeting).dialogmoteIdPair
                statusRepository.createMoteStatusEndring(
                    connection = connection,
                    moteId = id,
                    opprettetAv = meeting.opprettetAv,
                    status = meeting.status,
                    tilfelleStart = null,
                    isBehandlerMotedeltaker = true,
                )
                uuid
            }.first()
        }

        assertEquals(listOf(moteRepository.getMote(expected)), moteRepository.findOutdatedMoter(cutoff))
    }

    @Test
    fun `enhet lists are empty when the enhet has no meetings`() {
        assertTrue(moteRepository.getMoterForEnhet(UserConstants.ENHET_NR).isEmpty())
        assertTrue(moteRepository.getUnfinishedMoterForEnhet(UserConstants.ENHET_NR).isEmpty())
    }
}
