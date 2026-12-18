package no.nav.syfo.infrastructure.database.repository

import com.fasterxml.jackson.core.type.TypeReference
import no.nav.syfo.api.authentication.configuredJacksonMapper
import no.nav.syfo.application.IMoteRepository
import no.nav.syfo.domain.EnhetNr
import no.nav.syfo.domain.Personident
import no.nav.syfo.domain.Virksomhetsnummer
import no.nav.syfo.domain.dialogmote.Dialogmote
import no.nav.syfo.domain.dialogmote.DialogmoteTidSted
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerArbeidsgiver
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerArbeidstaker
import no.nav.syfo.domain.dialogmote.DialogmotedeltakerBehandler
import no.nav.syfo.domain.dialogmote.DocumentComponentDTO
import no.nav.syfo.domain.dialogmote.Referat
import no.nav.syfo.infrastructure.database.DatabaseInterface
import no.nav.syfo.infrastructure.database.model.PDialogmote
import no.nav.syfo.infrastructure.database.model.PMotedeltakerAnnen
import no.nav.syfo.infrastructure.database.model.PMotedeltakerArbeidsgiver
import no.nav.syfo.infrastructure.database.model.PMotedeltakerArbeidsgiverVarsel
import no.nav.syfo.infrastructure.database.model.PMotedeltakerArbeidstaker
import no.nav.syfo.infrastructure.database.model.PMotedeltakerArbeidstakerVarsel
import no.nav.syfo.infrastructure.database.model.PMotedeltakerBehandler
import no.nav.syfo.infrastructure.database.model.PMotedeltakerBehandlerVarsel
import no.nav.syfo.infrastructure.database.model.PMotedeltakerBehandlerVarselSvar
import no.nav.syfo.infrastructure.database.model.PReferat
import no.nav.syfo.infrastructure.database.model.PTidSted
import no.nav.syfo.infrastructure.database.model.toDialogmote
import no.nav.syfo.infrastructure.database.model.toDialogmoteDeltakerAnnen
import no.nav.syfo.infrastructure.database.model.toDialogmoteTidSted
import no.nav.syfo.infrastructure.database.model.toDialogmotedeltakerArbeidsgiver
import no.nav.syfo.infrastructure.database.model.toDialogmotedeltakerArbeidstaker
import no.nav.syfo.infrastructure.database.model.toDialogmotedeltakerBehandler
import no.nav.syfo.infrastructure.database.model.toDialogmotedeltakerBehandlerVarsel
import no.nav.syfo.infrastructure.database.model.toReferat
import no.nav.syfo.infrastructure.database.toList
import no.nav.syfo.infrastructure.cronjob.statusendring.toInstantOslo
import no.nav.syfo.infrastructure.database.toPMotedeltakerAnnen
import no.nav.syfo.infrastructure.database.toPMotedeltakerArbeidsgiver
import no.nav.syfo.infrastructure.database.toPMotedeltakerArbeidsgiverVarsel
import no.nav.syfo.infrastructure.database.toPMotedeltakerArbeidstaker
import no.nav.syfo.infrastructure.database.toPMotedeltakerArbeidstakerVarsel
import no.nav.syfo.infrastructure.database.toPMotedeltakerBehandler
import no.nav.syfo.infrastructure.database.toPMotedeltakerBehandlerVarsel
import no.nav.syfo.infrastructure.database.toPTidSted
import no.nav.syfo.util.toOffsetDateTimeUTC
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.LocalDateTime
import java.util.*

class MoteRepository(private val database: DatabaseInterface) : IMoteRepository {

    private val mapper = configuredJacksonMapper()

    override fun getMote(moteUUID: UUID): Dialogmote =
        database.connection.use { connection ->
            val dialogmote = connection.getMoteForUUID(moteUUID)
            connection.extendDialogmoteRelations(dialogmote)
        }

    override fun getMotedeltakerBehandler(moteId: Int): DialogmotedeltakerBehandler? =
        database.connection.use { connection ->
            connection.getBehandler(moteId)
        }

    override fun getMoterForPersonident(personident: Personident): List<Dialogmote> =
        getMoter(GET_DIALOGMOTER_FOR_PERSONIDENT_QUERY, personident.value)

    override fun getMoterForEnhet(enhetNr: EnhetNr): List<Dialogmote> =
        getMoter(GET_DIALOGMOTER_FOR_ENHET, enhetNr.value)

    override fun getUnfinishedMoterForEnhet(enhetNr: EnhetNr): List<Dialogmote> =
        getMoter(GET_UNFINISHED_MOTER_FOR_ENHET, enhetNr.value)

    override fun getUnfinishedMoterForVeileder(veilederIdent: String): List<Dialogmote> =
        getMoter(GET_UNFINISHED_MOTER_FOR_VEILEDER, veilederIdent)

    override fun getMotedeltakerArbeidstaker(moteId: Int): DialogmotedeltakerArbeidstaker =
        database.connection.use { connection ->
            connection.getMotedeltakerArbeidstaker(moteId)
        }

    override fun getMotedeltakerArbeidsgiver(moteId: Int): DialogmotedeltakerArbeidsgiver =
        database.connection.use { connection ->
            connection.getMotedeltakerArbeidsgiver(moteId)
        }

    override fun getTidSted(moteId: Int): List<DialogmoteTidSted> =
        database.connection.use { connection ->
            connection.getTidSted(moteId)
                .map { it.toDialogmoteTidSted() }
        }

    override fun getReferatForMote(moteUUID: UUID): List<Referat> =
        database.connection.use { connection ->
            val referater = connection.prepareStatement(GET_REFERAT_FOR_MOTE_UUID).use {
                it.setString(1, moteUUID.toString())
                it.executeQuery().toList { toPReferat() }
            }
            referater.map { referat ->
                val arbeidstaker = connection.getPMotedeltakerArbeidstaker(referat.moteId)
                val arbeidsgiver = connection.getPMotedeltakerArbeidsgiver(referat.moteId)
                val andreDeltakere = connection.getAndreDeltakereForReferatID(referat.id)
                    .map { it.toDialogmoteDeltakerAnnen() }

                referat.toReferat(
                    andreDeltakere = andreDeltakere,
                    motedeltakerArbeidstakerId = arbeidstaker.id,
                    motedeltakerArbeidsgiverId = arbeidsgiver.id,
                )
            }
        }

    override fun getReferat(referatUUID: UUID): Referat? =
        database.connection.use { connection ->
            val referat = connection.prepareStatement(GET_REFERAT_QUERY).use {
                it.setString(1, referatUUID.toString())
                it.executeQuery().toList { toPReferat() }.firstOrNull()
            } ?: return null

            val arbeidstaker = connection.getPMotedeltakerArbeidstaker(referat.moteId)
            val arbeidsgiver = connection.getPMotedeltakerArbeidsgiver(referat.moteId)
            val andreDeltakere = connection.getAndreDeltakereForReferatID(referat.id)
                .map { it.toDialogmoteDeltakerAnnen() }

            referat.toReferat(
                andreDeltakere = andreDeltakere,
                motedeltakerArbeidstakerId = arbeidstaker.id,
                motedeltakerArbeidsgiverId = arbeidsgiver.id,
            )
        }

    override fun getFerdigstilteReferatWithoutJournalpostArbeidstakerList(): List<Pair<Personident, Referat>> =
        database.connection.use { connection ->
            val referater = connection.prepareStatement(GET_FERDIGSTILTE_REFERAT_WITHOUT_JOURNALPOST_ARBEIDSTAKER).use {
                it.executeQuery().toList { toPReferat() }
            }
            referater.map { referat ->
                val arbeidstaker = connection.getPMotedeltakerArbeidstaker(referat.moteId)
                val arbeidsgiver = connection.getPMotedeltakerArbeidsgiver(referat.moteId)
                val andreDeltakere = connection.getAndreDeltakereForReferatID(referat.id)
                    .map { it.toDialogmoteDeltakerAnnen() }

                arbeidstaker.personident to
                    referat.toReferat(
                        andreDeltakere = andreDeltakere,
                        motedeltakerArbeidstakerId = arbeidstaker.id,
                        motedeltakerArbeidsgiverId = arbeidsgiver.id,
                    )
            }
        }

    override fun getFerdigstilteReferatWithoutJournalpostArbeidsgiverList(): List<Triple<Virksomhetsnummer, Personident, Referat>> =
        database.connection.use { connection ->
            val referater = connection.prepareStatement(GET_FERDIGSTILTE_REFERAT_WITHOUT_JOURNALPOST_ARBEIDSGIVER).use {
                it.executeQuery().toList {
                    Pair(Virksomhetsnummer(getString("virksomhetsnummer")), toPReferat())
                }
            }
            referater.map { (virksomhetsnummer, referat) ->
                val arbeidstaker = connection.getPMotedeltakerArbeidstaker(referat.moteId)
                val arbeidsgiver = connection.getPMotedeltakerArbeidsgiver(referat.moteId)
                val andreDeltakere = connection.getAndreDeltakereForReferatID(referat.id)
                    .map { it.toDialogmoteDeltakerAnnen() }

                Triple(
                    virksomhetsnummer,
                    arbeidstaker.personident,
                    referat.toReferat(
                        andreDeltakere = andreDeltakere,
                        motedeltakerArbeidstakerId = arbeidstaker.id,
                        motedeltakerArbeidsgiverId = arbeidsgiver.id,
                    )
                )
            }
        }

    override fun findOutdatedMoter(cutoff: LocalDateTime): List<Dialogmote> =
        database.connection.use { connection ->
            val dialogmoter = connection.prepareStatement(FIND_OUTDATED_MOTER).use {
                it.setTimestamp(1, Timestamp.from(cutoff.toInstantOslo()))
                it.executeQuery().toList { toPDialogmote() }
            }
            connection.loadDialogmoteRelations(dialogmoter)
        }

    private fun Connection.extendDialogmoteRelations(dialogmote: PDialogmote): Dialogmote {
        val arbeidstaker = this.getMotedeltakerArbeidstaker(dialogmote.id)
        val arbeidsgiver = this.getMotedeltakerArbeidsgiver(dialogmote.id)
        val tidSted = this.getTidSted(dialogmote.id)

        return dialogmote.toDialogmote(
            dialogmotedeltakerArbeidstaker = arbeidstaker,
            dialogmotedeltakerArbeidsgiver = arbeidsgiver,
            dialogmotedeltakerBehandler = this.getBehandler(dialogmote.id),
            dialogmoteTidStedList = tidSted.map { it.toDialogmoteTidSted() },
            referatList = this.getReferater(dialogmote.id, arbeidstaker.id, arbeidsgiver.id)
        )
    }

    private fun getMoter(query: String, parameter: String): List<Dialogmote> =
        database.connection.use { connection ->
            val dialogmoter = connection.prepareStatement(query).use {
                it.setString(1, parameter)
                it.executeQuery().toList { toPDialogmote() }
            }
            connection.loadDialogmoteRelations(dialogmoter)
        }

    private fun Connection.loadDialogmoteRelations(dialogmoter: List<PDialogmote>): List<Dialogmote> {
        if (dialogmoter.isEmpty()) return emptyList()

        val moteIds = dialogmoter.map { it.id }
        val arbeidstakere = queryByIds(GET_ARBEIDSTAKERE_FOR_MOTER, moteIds) { toPMotedeltakerArbeidstaker() }
            .groupBy { it.moteId }
        val arbeidsgivere = queryByIds(GET_ARBEIDSGIVERE_FOR_MOTER, moteIds) { toPMotedeltakerArbeidsgiver() }
            .groupBy { it.moteId }
        val behandlere = queryByIds(GET_AKTIVE_BEHANDLERE_FOR_MOTER, moteIds) { toPMotedeltakerBehandler() }
            .associateBy { it.moteId }
        val tidSteder = queryByIds(GET_TID_STED_FOR_MOTER, moteIds) { toPTidSted() }
            .groupBy { it.moteId }
        val referater = queryByIds(GET_REFERATER_FOR_MOTER, moteIds) { toPReferat() }
            .groupBy { it.moteId }

        val arbeidstakerVarsler =
            queryByIds(GET_VARSLER_FOR_ARBEIDSTAKERE, arbeidstakere.values.map { it.single().id }) {
                toPMotedeltakerArbeidstakerVarsel()
            }.groupBy { it.motedeltakerArbeidstakerId }
        val arbeidsgiverVarsler =
            queryByIds(GET_VARSLER_FOR_ARBEIDSGIVERE, arbeidsgivere.values.map { it.single().id }) {
                toPMotedeltakerArbeidsgiverVarsel()
            }.groupBy { it.motedeltakerArbeidsgiverId }
        val behandlerVarsler = queryByIds(GET_VARSLER_FOR_BEHANDLERE, behandlere.values.map { it.id }) {
            toPMotedeltakerBehandlerVarsel()
        }.groupBy { it.motedeltakerBehandlerId }
        val behandlerSvar = queryByIds(GET_SVAR_FOR_BEHANDLERVARSLER, behandlerVarsler.values.flatten().map { it.id }) {
            toPMotedeltakerBehandlerVarselSvar()
        }.groupBy { it.motedeltakerBehandlerVarselId }
        val andreDeltakere = queryByIds(GET_ANDRE_DELTAKERE_FOR_REFERATER, referater.values.flatten().map { it.id }) {
            toPMotedeltakerAnnen()
        }.groupBy { it.moteReferatId }

        return dialogmoter.map { mote ->
            val arbeidstaker = arbeidstakere[mote.id].orEmpty().single()
            val arbeidsgiver = arbeidsgivere[mote.id].orEmpty().single()
            return@map mote.toDialogmote(
                dialogmotedeltakerArbeidstaker = arbeidstaker.toDialogmotedeltakerArbeidstaker(arbeidstakerVarsler[arbeidstaker.id].orEmpty()),
                dialogmotedeltakerArbeidsgiver = arbeidsgiver.toDialogmotedeltakerArbeidsgiver(arbeidsgiverVarsler[arbeidsgiver.id].orEmpty()),
                dialogmotedeltakerBehandler = behandlere[mote.id]?.let { behandler ->
                    val varsler = behandlerVarsler[behandler.id].orEmpty().map { varsel ->
                        varsel.toDialogmotedeltakerBehandlerVarsel(behandlerSvar[varsel.id].orEmpty())
                    }
                    behandler.toDialogmotedeltakerBehandler(varsler)
                },
                dialogmoteTidStedList = tidSteder[mote.id].orEmpty().map { it.toDialogmoteTidSted() },
                referatList = referater[mote.id].orEmpty().map { referat ->
                    referat.toReferat(
                        andreDeltakere = andreDeltakere[referat.id].orEmpty().map { it.toDialogmoteDeltakerAnnen() },
                        motedeltakerArbeidstakerId = arbeidstaker.id,
                        motedeltakerArbeidsgiverId = arbeidsgiver.id,
                    )
                },
            )
        }
    }

    private fun <T> Connection.queryByIds(query: String, ids: List<Int>, mapRow: ResultSet.() -> T): List<T> {
        if (ids.isEmpty()) return emptyList()

        val idArray = createArrayOf("integer", ids.toTypedArray())
        try {
            return prepareStatement(query).use { statement ->
                statement.setArray(1, idArray)
                statement.executeQuery().use { it.toList(mapRow) }
            }
        } finally {
            idArray.free()
        }
    }

    private fun Connection.getMotedeltakerArbeidsgiver(moteId: Int): DialogmotedeltakerArbeidsgiver {
        val arbeidsgiver = this.getPMotedeltakerArbeidsgiver(moteId)
        val varsler = this.getMotedeltakerArbeidsgiverVarsler(arbeidsgiver.id)
        return arbeidsgiver.toDialogmotedeltakerArbeidsgiver(varsler)
    }

    private fun Connection.getMotedeltakerArbeidstaker(moteId: Int): DialogmotedeltakerArbeidstaker {
        val arbeidstaker = this.getPMotedeltakerArbeidstaker(moteId)
        val varsler = this.getMotedeltakerArbeidstakerVarsler(arbeidstaker.id)
        return arbeidstaker.toDialogmotedeltakerArbeidstaker(varsler)
    }

    private fun Connection.getBehandler(moteId: Int): DialogmotedeltakerBehandler? {
        val behandler = this.getPMotedeltakerBehandler(moteId) ?: return null
        val pVarsler = this.getMotedeltakerBehandlerVarsler(behandler.id)
        val varsler = pVarsler.map { pVarsel ->
            val varselSvar = this.getMoteDeltakerBehandlerVarselSvar(pVarsel.id)
            pVarsel.toDialogmotedeltakerBehandlerVarsel(varselSvar)
        }
        return behandler.toDialogmotedeltakerBehandler(varsler)
    }

    private fun Connection.getReferater(dialogmoteId: Int, arbeidstakerId: Int, arbeidsgiverId: Int): List<Referat> {
        val pReferater = this.getReferat(dialogmoteId)
        val referater = pReferater.map { referat ->
            val andreDeltakere = this.getAndreDeltakereForReferatID(referat.id)
                .map { it.toDialogmoteDeltakerAnnen() }
            referat.toReferat(
                andreDeltakere = andreDeltakere,
                motedeltakerArbeidstakerId = arbeidstakerId,
                motedeltakerArbeidsgiverId = arbeidsgiverId,
            )
        }
        return referater
    }

    private fun Connection.getMoteForUUID(moteUUID: UUID): PDialogmote =
        this.prepareStatement(GET_DIALOGMOTE_FOR_UUID_QUERY).use {
            it.setString(1, moteUUID.toString())
            it.executeQuery().toList { toPDialogmote() }
        }.first()

    private fun Connection.getPMotedeltakerArbeidstaker(moteId: Int): PMotedeltakerArbeidstaker =
        this.prepareStatement(GET_MOTEDELTAKER_ARBEIDSTAKER).use {
            it.setInt(1, moteId)
            it.executeQuery().toList { toPMotedeltakerArbeidstaker() }
        }.single()

    private fun Connection.getMotedeltakerArbeidstakerVarsler(arbeidstakerId: Int): List<PMotedeltakerArbeidstakerVarsel> =
        this.prepareStatement(GET_VARSLER_MOTEDELTAKER_ARBEIDSTAKER).use {
            it.setInt(1, arbeidstakerId)
            it.executeQuery().toList { toPMotedeltakerArbeidstakerVarsel() }
        }

    private fun Connection.getPMotedeltakerArbeidsgiver(moteId: Int): PMotedeltakerArbeidsgiver =
        this.prepareStatement(GET_MOTEDELTAGER_ARBEIDSGIVER).use {
            it.setInt(1, moteId)
            it.executeQuery().toList { toPMotedeltakerArbeidsgiver() }
        }.single()

    private fun Connection.getMotedeltakerArbeidsgiverVarsler(arbeidsgiverId: Int): List<PMotedeltakerArbeidsgiverVarsel> =
        this.prepareStatement(GET_VARSLER_MOTEDELTAKER_ARBEIDSGIVER).use {
            it.setInt(1, arbeidsgiverId)
            it.executeQuery().toList { toPMotedeltakerArbeidsgiverVarsel() }
        }

    private fun Connection.getPMotedeltakerBehandler(moteId: Int): PMotedeltakerBehandler? =
        this.prepareStatement(GET_MOTEDELTAKER_BEHANDLER).use {
            it.setInt(1, moteId)
            it.executeQuery().toList { toPMotedeltakerBehandler() }
        }.firstOrNull()

    private fun Connection.getMotedeltakerBehandlerVarsler(behandlerId: Int): List<PMotedeltakerBehandlerVarsel> =
        this.prepareStatement(GET_VARSLER_MOTEDELTAKER_BEHANDLER).use {
            it.setInt(1, behandlerId)
            it.executeQuery().toList { toPMotedeltakerBehandlerVarsel() }
        }

    internal fun Connection.getMoteDeltakerBehandlerVarselSvar(varselId: Int): List<PMotedeltakerBehandlerVarselSvar> =
        this.prepareStatement(GET_VARSEL_SVAR_MOTEDELTAKER_BEHANDLER).use {
            it.setInt(1, varselId)
            it.executeQuery().toList { toPMotedeltakerBehandlerVarselSvar() }
        }

    private fun Connection.getTidSted(moteId: Int): List<PTidSted> =
        this.prepareStatement(GET_TID_STED_FOR_MOTE).use {
            it.setInt(1, moteId)
            it.executeQuery().toList { toPTidSted() }
        }

    private fun Connection.getReferat(moteId: Int): List<PReferat> =
        this.prepareStatement(GET_REFERAT_FOR_MOTE_ID).use {
            it.setInt(1, moteId)
            it.executeQuery().toList { toPReferat() }
        }

    private fun Connection.getAndreDeltakereForReferatID(referatId: Int): List<PMotedeltakerAnnen> =
        this.prepareStatement(GET_ANDRE_DELTAKERE_FOR_REFERAT_ID).use {
            it.setInt(1, referatId)
            it.executeQuery().toList { toPMotedeltakerAnnen() }
        }

    private fun ResultSet.toPReferat(): PReferat =
        PReferat(
            id = getInt("id"),
            uuid = UUID.fromString(getString("uuid")),
            createdAt = getTimestamp("created_at").toLocalDateTime(),
            updatedAt = getTimestamp("updated_at").toLocalDateTime(),
            moteId = getInt("mote_id"),
            digitalt = getBoolean("digitalt"),
            begrunnelseEndring = getString("begrunnelse_endring"),
            situasjon = getString("situasjon"),
            konklusjon = getString("konklusjon"),
            arbeidstakerOppgave = getString("arbeidstaker_oppgave"),
            arbeidsgiverOppgave = getString("arbeidsgiver_oppgave"),
            veilederOppgave = getString("veileder_oppgave"),
            behandlerOppgave = getString("behandler_oppgave"),
            narmesteLederNavn = getString("narmeste_leder_navn"),
            document = mapper.readValue(getString("document"), object : TypeReference<List<DocumentComponentDTO>>() {}),
            pdfId = getInt("pdf_id"),
            journalpostIdArbeidstaker = getString("journalpost_id"),
            lestDatoArbeidstaker = getTimestamp("lest_dato_arbeidstaker")?.toLocalDateTime(),
            lestDatoArbeidsgiver = getTimestamp("lest_dato_arbeidsgiver")?.toLocalDateTime(),
            brevBestillingsId = getString("brev_bestilling_id"),
            brevBestiltTidspunkt = getTimestamp("brev_bestilt_tidspunkt")?.toLocalDateTime(),
            ferdigstilt = getBoolean("ferdigstilt"),
        )

    companion object {
        private const val GET_DIALOGMOTE_FOR_UUID_QUERY =
            """
                SELECT *
                FROM MOTE
                WHERE uuid = ?
            """

        private const val GET_DIALOGMOTER_FOR_PERSONIDENT_QUERY =
            """
                SELECT m.id, m.uuid, m.created_at, m.updated_at, m.status, m.opprettet_av, m.tildelt_veileder_ident, m.tildelt_enhet
                FROM MOTE m
                INNER JOIN MOTEDELTAKER_ARBEIDSTAKER a ON a.mote_id = m.id
                WHERE a.personident = ?
                ORDER BY m.created_at DESC
            """

        private const val GET_DIALOGMOTER_FOR_ENHET =
            """
                SELECT id, uuid, created_at, updated_at, status, opprettet_av, tildelt_veileder_ident, tildelt_enhet
                FROM MOTE
                WHERE tildelt_enhet = ?
                ORDER BY MOTE.created_at DESC
            """

        private const val GET_UNFINISHED_MOTER_FOR_ENHET =
            """
                SELECT id, uuid, created_at, updated_at, status, opprettet_av, tildelt_veileder_ident, tildelt_enhet
                FROM MOTE
                WHERE tildelt_enhet = ? AND status IN ('INNKALT', 'NYTT_TID_STED', 'ENDRET')
                ORDER BY MOTE.created_at DESC
            """

        private const val GET_ARBEIDSTAKERE_FOR_MOTER =
            """
                SELECT id, uuid, created_at, updated_at, mote_id, personident
                FROM MOTEDELTAKER_ARBEIDSTAKER
                WHERE mote_id = ANY(?)
            """

        private const val GET_ARBEIDSGIVERE_FOR_MOTER =
            """
                SELECT id, uuid, created_at, updated_at, mote_id, virksomhetsnummer
                FROM MOTEDELTAKER_ARBEIDSGIVER
                WHERE mote_id = ANY(?)
            """

        private const val GET_AKTIVE_BEHANDLERE_FOR_MOTER =
            """
                SELECT DISTINCT ON (mote_id) id, uuid, created_at, updated_at, mote_id, personident,
                       behandler_ref, behandler_navn, behandler_kontor, behandler_type, mottar_referat, deltatt
                FROM MOTEDELTAKER_BEHANDLER
                WHERE mote_id = ANY(?)
                ORDER BY mote_id, created_at DESC, id DESC
            """

        private const val GET_TID_STED_FOR_MOTER =
            """
                SELECT id, uuid, created_at, updated_at, mote_id, sted, tid, videolink
                FROM TID_STED
                WHERE mote_id = ANY(?)
            """

        private const val GET_REFERATER_FOR_MOTER =
            """
                SELECT id, uuid, created_at, updated_at, mote_id, digitalt, begrunnelse_endring, situasjon,
                       konklusjon, arbeidstaker_oppgave, arbeidsgiver_oppgave, veileder_oppgave, behandler_oppgave,
                       narmeste_leder_navn, document, pdf_id, journalpost_id, lest_dato_arbeidstaker,
                       lest_dato_arbeidsgiver, brev_bestilling_id, brev_bestilt_tidspunkt, ferdigstilt
                FROM MOTE_REFERAT
                WHERE mote_id = ANY(?)
                ORDER BY mote_id, created_at DESC
            """

        private const val GET_VARSLER_FOR_ARBEIDSTAKERE =
            """
                SELECT id, uuid, created_at, updated_at, motedeltaker_arbeidstaker_id, varseltype, digitalt, pdf_id,
                       status, lest_dato, fritekst, document, journalpost_id, brev_bestilling_id, brev_bestilt_tidspunkt,
                       svar_type, svar_tekst, svar_tidspunkt, svar_published_to_kafka_at
                FROM MOTEDELTAKER_ARBEIDSTAKER_VARSEL
                WHERE motedeltaker_arbeidstaker_id = ANY(?)
                ORDER BY motedeltaker_arbeidstaker_id, created_at DESC
            """

        private const val GET_VARSLER_FOR_ARBEIDSGIVERE =
            """
                SELECT id, uuid, created_at, updated_at, motedeltaker_arbeidsgiver_id, varseltype, pdf_id, status,
                       lest_dato, fritekst, document, svar_type, svar_tekst, svar_tidspunkt, svar_published_to_kafka_at
                FROM MOTEDELTAKER_ARBEIDSGIVER_VARSEL
                WHERE motedeltaker_arbeidsgiver_id = ANY(?)
                ORDER BY motedeltaker_arbeidsgiver_id, created_at DESC
            """

        private const val GET_VARSLER_FOR_BEHANDLERE =
            """
                SELECT id, uuid, created_at, updated_at, motedeltaker_behandler_id, varseltype, pdf_id, status, fritekst, document
                FROM MOTEDELTAKER_BEHANDLER_VARSEL
                WHERE motedeltaker_behandler_id = ANY(?)
                ORDER BY motedeltaker_behandler_id, created_at DESC
            """

        private const val GET_SVAR_FOR_BEHANDLERVARSLER =
            """
                SELECT id, uuid, created_at, motedeltaker_behandler_varsel_id, svar_type, svar_tekst, msg_id, svar_published_to_kafka_at
                FROM MOTEDELTAKER_BEHANDLER_VARSEL_SVAR
                WHERE motedeltaker_behandler_varsel_id = ANY(?)
                ORDER BY motedeltaker_behandler_varsel_id, created_at DESC
            """

        private const val GET_ANDRE_DELTAKERE_FOR_REFERATER =
            """
                SELECT id, uuid, created_at, updated_at, mote_referat_id, funksjon, navn
                FROM MOTEDELTAKER_ANNEN
                WHERE mote_referat_id = ANY(?)
            """

        private const val GET_UNFINISHED_MOTER_FOR_VEILEDER =
            """
                SELECT id, uuid, created_at, updated_at, status, opprettet_av, tildelt_veileder_ident, tildelt_enhet
                FROM MOTE
                WHERE tildelt_veileder_ident = ? AND status IN ('INNKALT', 'NYTT_TID_STED', 'ENDRET')
                ORDER BY MOTE.created_at DESC
            """

        private const val GET_MOTEDELTAKER_ARBEIDSTAKER =
            """
                SELECT *
                FROM MOTEDELTAKER_ARBEIDSTAKER
                WHERE mote_id = ?
            """

        private const val GET_VARSLER_MOTEDELTAKER_ARBEIDSTAKER =
            """
                SELECT *
                FROM MOTEDELTAKER_ARBEIDSTAKER_VARSEL
                WHERE motedeltaker_arbeidstaker_id = ?
                ORDER BY created_at DESC
            """

        private const val GET_MOTEDELTAGER_ARBEIDSGIVER =
            """
                SELECT *
                FROM MOTEDELTAKER_ARBEIDSGIVER
                WHERE mote_id = ?
            """

        private const val GET_VARSLER_MOTEDELTAKER_ARBEIDSGIVER =
            """
                SELECT *
                FROM MOTEDELTAKER_ARBEIDSGIVER_VARSEL
                WHERE motedeltaker_arbeidsgiver_id = ?
                ORDER BY created_at DESC
            """

        // Latest row is the active behandler; replaced behandlere are kept for history
        private const val GET_MOTEDELTAKER_BEHANDLER =
            """
                SELECT *
                FROM MOTEDELTAKER_BEHANDLER
                WHERE mote_id = ?
                ORDER BY created_at DESC, id DESC
                LIMIT 1
            """

        private const val GET_VARSLER_MOTEDELTAKER_BEHANDLER =
            """
                SELECT *
                FROM MOTEDELTAKER_BEHANDLER_VARSEL
                WHERE motedeltaker_behandler_id = ?
                ORDER BY created_at DESC
            """

        private const val GET_VARSEL_SVAR_MOTEDELTAKER_BEHANDLER =
            """
                SELECT *
                FROM MOTEDELTAKER_BEHANDLER_VARSEL_SVAR
                WHERE motedeltaker_behandler_varsel_id = ?
                ORDER BY created_at DESC
            """

        private const val GET_TID_STED_FOR_MOTE =
            """
                SELECT *
                FROM TID_STED
                WHERE mote_id = ?
            """

        private const val GET_REFERAT_QUERY =
            """
                SELECT *
                FROM MOTE_REFERAT
                WHERE uuid = ?
            """

        private const val GET_REFERAT_FOR_MOTE_UUID =
            """
                SELECT MOTE_REFERAT.*
                FROM MOTE INNER JOIN MOTE_REFERAT on (MOTE.id = MOTE_REFERAT.mote_id)
                WHERE MOTE.uuid = ?
                ORDER BY MOTE_REFERAT.created_at DESC
            """

        private const val GET_REFERAT_FOR_MOTE_ID =
            """
                SELECT MOTE_REFERAT.*
                FROM MOTE INNER JOIN MOTE_REFERAT on (MOTE.id = MOTE_REFERAT.mote_id)
                WHERE MOTE.id = ?
                ORDER BY MOTE_REFERAT.created_at DESC
            """

        private const val GET_ANDRE_DELTAKERE_FOR_REFERAT_ID =
            """
                SELECT *
                FROM MOTEDELTAKER_ANNEN
                WHERE mote_referat_id = ?
            """

        private const val GET_FERDIGSTILTE_REFERAT_WITHOUT_JOURNALPOST_ARBEIDSTAKER =
            """
                SELECT MOTE_REFERAT.*
                FROM MOTE INNER JOIN MOTE_REFERAT ON (MOTE.ID = MOTE_REFERAT.MOTE_ID)
                    INNER JOIN MOTEDELTAKER_ARBEIDSTAKER ON (MOTE.ID = MOTEDELTAKER_ARBEIDSTAKER.MOTE_ID) 
                WHERE MOTE_REFERAT.journalpost_id IS NULL AND MOTE_REFERAT.ferdigstilt = true
                ORDER BY MOTE_REFERAT.created_at ASC
                LIMIT 20
            """

        private const val GET_FERDIGSTILTE_REFERAT_WITHOUT_JOURNALPOST_ARBEIDSGIVER =
            """
                SELECT MOTEDELTAKER_ARBEIDSGIVER.VIRKSOMHETSNUMMER, MOTE_REFERAT.*
                FROM MOTE INNER JOIN MOTE_REFERAT ON (MOTE.ID = MOTE_REFERAT.MOTE_ID)
                          INNER JOIN MOTEDELTAKER_ARBEIDSGIVER ON (MOTE.ID = MOTEDELTAKER_ARBEIDSGIVER.MOTE_ID) 
                WHERE MOTE_REFERAT.journalpost_ag_id IS NULL AND MOTE_REFERAT.ferdigstilt = true
                ORDER BY MOTE_REFERAT.created_at ASC
                LIMIT 20
            """

        private const val FIND_OUTDATED_MOTER =
            """
                SELECT m.id, m.uuid, m.created_at, m.updated_at, m.status, m.opprettet_av, m.tildelt_veileder_ident, m.tildelt_enhet
                FROM MOTE m
                    INNER JOIN MOTE_STATUS_ENDRET s1 ON (m.id = s1.mote_id) 
                    INNER JOIN TID_STED t1 ON (m.id = t1.mote_id)
                WHERE s1.created_at = (SELECT max(s2.created_at) FROM MOTE_STATUS_ENDRET s2 WHERE s2.mote_id = m.id)
                    AND t1.created_at = (SELECT max(t2.created_at) FROM TID_STED t2 WHERE t2.mote_id = m.id)
                    AND s1.status in ('INNKALT','NYTT_TID_STED','ENDRET')
                    AND t1.tid < ?
                LIMIT 200
            """
    }
}

fun ResultSet.toPDialogmote(): PDialogmote =
    PDialogmote(
        id = getInt("id"),
        uuid = UUID.fromString(getString("uuid")),
        createdAt = getTimestamp("created_at").toLocalDateTime(),
        updatedAt = getTimestamp("updated_at").toLocalDateTime(),
        status = getString("status"),
        opprettetAv = getString("opprettet_av"),
        tildeltVeilederIdent = getString("tildelt_veileder_ident"),
        tildeltEnhet = getString("tildelt_enhet")
    )

private fun ResultSet.toPMotedeltakerBehandlerVarselSvar(): PMotedeltakerBehandlerVarselSvar =
    PMotedeltakerBehandlerVarselSvar(
        id = getInt("id"),
        uuid = UUID.fromString(getString("uuid")),
        createdAt = getTimestamp("created_at").toLocalDateTime(),
        motedeltakerBehandlerVarselId = getInt("motedeltaker_behandler_varsel_id"),
        svarType = getString("svar_type"),
        svarTekst = getString("svar_tekst"),
        msgId = getString("msg_id"),
        svarPublishedToKafkaAt = getTimestamp("svar_published_to_kafka_at")?.toLocalDateTime()?.toOffsetDateTimeUTC(),
    )
