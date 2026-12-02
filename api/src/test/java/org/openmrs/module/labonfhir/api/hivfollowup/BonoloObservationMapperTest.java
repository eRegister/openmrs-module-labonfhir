package org.openmrs.module.labonfhir.api.hivfollowup;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.openmrs.module.labonfhir.api.hivfollowup.Fixtures.ALLERGIES;
import static org.openmrs.module.labonfhir.api.hivfollowup.Fixtures.BONOLO_GROUP;
import static org.openmrs.module.labonfhir.api.hivfollowup.Fixtures.DISTRICT;
import static org.openmrs.module.labonfhir.api.hivfollowup.Fixtures.E_LOCKER_MASERU;
import static org.openmrs.module.labonfhir.api.hivfollowup.Fixtures.LOCKER_TYPE;
import static org.openmrs.module.labonfhir.api.hivfollowup.Fixtures.MASERU_MALL;
import static org.openmrs.module.labonfhir.api.hivfollowup.Fixtures.NEXT_COLLECTION_DATE;
import static org.openmrs.module.labonfhir.api.hivfollowup.Fixtures.TYPE_OF_VISIT;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.module.labonfhir.api.prescription.BonoloConcepts;

/** Runs on the Bonolo Health group of the test patient's encounter 9b150200 (REST fixture). */
public class BonoloObservationMapperTest {

	private static final String GROUP_OBS = "81624aac-5be1-4fb5-9890-049ea9e78a8f";

	private static final String E_LOCKER_OBS = "402ec69a-f3af-49f0-9e80-724163b540e2";

	private HivFollowUpConfig config;

	private BonoloObservationMapper mapper;

	private Encounter encounter;

	@Before
	public void setUp() throws Exception {
		config = Fixtures.config();
		mapper = new BonoloObservationMapper(config, new ConceptCodings(Fixtures.conceptTranslator()));
		encounter = Fixtures.encounter("encounter-9b150200.json");
	}

	private static Observation byConcept(List<Observation> observations, String conceptUuid) {
		return observations.stream().filter(o -> conceptUuid.equals(o.getCode().getCodingFirstRep().getCode()))
		        .findFirst().orElseThrow(() -> new AssertionError("no Observation for concept " + conceptUuid));
	}

	private static List<String> codes(List<Observation> observations) {
		return observations.stream().map(o -> o.getCode().getCodingFirstRep().getCode()).collect(Collectors.toList());
	}

	@Test
	public void mapsTheConfiguredMembersThatHaveAValueAndTheParent() {
		List<Observation> observations = mapper.map(encounter);

		// parent first, then members in configured order; next collection date and days till are left out
		assertThat(codes(observations),
		    contains(BONOLO_GROUP, TYPE_OF_VISIT, LOCKER_TYPE, DISTRICT, E_LOCKER_MASERU, ALLERGIES));
	}

	@Test
	public void parentPointsToEachMember() {
		List<Observation> observations = mapper.map(encounter);
		Observation parent = byConcept(observations, BONOLO_GROUP);

		assertThat(parent.getIdElement().getIdPart(), equalTo(GROUP_OBS));
		assertThat(parent.hasValue(), is(false));
		List<String> members = parent.getHasMember().stream().map(Reference::getReference).collect(Collectors.toList());
		assertThat(members, hasSize(5));
		assertThat(members, hasItem("Observation/" + E_LOCKER_OBS));
	}

	@Test
	public void codedMemberCarriesAnswerConceptSubjectEncounterPerformerAndIdentifier() {
		Observation eLocker = byConcept(mapper.map(encounter), E_LOCKER_MASERU);

		assertThat(eLocker.getIdElement().getIdPart(), equalTo(E_LOCKER_OBS));
		assertThat(eLocker.getStatus(), equalTo(Observation.ObservationStatus.FINAL));
		Coding answer = eLocker.getValueCodeableConcept().getCodingFirstRep();
		assertThat(answer.getSystem(), equalTo(BonoloConcepts.SYSTEM_CONCEPT));
		assertThat(answer.getCode(), equalTo(MASERU_MALL));
		assertThat(answer.getDisplay(), equalTo("Maseru Mall"));
		assertThat(eLocker.getSubject().getReference(), equalTo("Patient/" + Fixtures.PATIENT));
		assertThat(eLocker.getEncounter().getReference(), equalTo("Encounter/" + Fixtures.ENCOUNTER_LATEST));
		assertThat(eLocker.getPerformerFirstRep().getReference(), equalTo("Practitioner/" + Fixtures.PROVIDER));
		assertThat(eLocker.getEffectiveDateTimeType().getValue(), equalTo(encounter.getEncounterDatetime()));
		assertThat(eLocker.getIdentifierFirstRep().getSystem(), equalTo("http://fhir.health.gov.ls/sid/eregister-obs-uuid"));
		assertThat(eLocker.getIdentifierFirstRep().getValue(), equalTo(E_LOCKER_OBS));
		Coding category = eLocker.getCategoryFirstRep().getCodingFirstRep();
		assertThat(category.getSystem(), equalTo("http://terminology.hl7.org/CodeSystem/observation-category"));
		assertThat(category.getCode(), equalTo("social-history"));
	}

	@Test
	public void fieldListIsConfigDriven_dateBecomesDayPrecisionDateTime() {
		List<String> fields = new ArrayList<>(config.getBonoloFieldUuids());
		fields.add(NEXT_COLLECTION_DATE);
		when(config.getBonoloFieldUuids()).thenReturn(fields);

		Observation next = byConcept(mapper.map(encounter), NEXT_COLLECTION_DATE);

		assertThat(next.getValueDateTimeType().getPrecision(), equalTo(TemporalPrecisionEnum.DAY));
		assertThat(next.getValueDateTimeType().getValueAsString(), equalTo("2026-11-24"));
	}

	@Test
	public void textValueBecomesValueString() {
		Obs member = memberObs(TYPE_OF_VISIT);
		member.setValueCoded(null);
		member.setValueText("Walk-in");

		assertThat(byConcept(mapper.map(encounter), TYPE_OF_VISIT).getValueStringType().getValue(), equalTo("Walk-in"));
	}

	@Test
	public void editedMember_voidedObsIsRetractedAndLeftOutOfTheGroup() {
		Obs edited = memberObs(E_LOCKER_MASERU);
		edited.setVoided(true);

		List<Observation> observations = mapper.map(encounter);

		Observation retracted = byConcept(observations, E_LOCKER_MASERU);
		assertThat(retracted.getStatus(), equalTo(Observation.ObservationStatus.ENTEREDINERROR));
		List<String> members = byConcept(observations, BONOLO_GROUP).getHasMember().stream()
		        .map(Reference::getReference).collect(Collectors.toList());
		assertThat(members, not(hasItem("Observation/" + E_LOCKER_OBS)));
		assertThat(members, hasSize(4));
	}

	@Test
	public void voidedGroupRetractsParentAndMembers() {
		Obs group = groupObs();
		group.setVoided(true);
		group.getGroupMembers(true).forEach(m -> m.setVoided(true));

		List<Observation> observations = mapper.map(encounter);

		assertThat(observations, hasSize(6));
		assertThat(observations.stream().allMatch(o -> o.getStatus() == Observation.ObservationStatus.ENTEREDINERROR),
		    is(true));
	}

	private static final String RETURN_VISIT_DATE = "88489023-783b-4021-b7a9-05ca9877bf67";

	private Obs returnVisitDate(String uuid) throws Exception {
		when(config.getFormFieldUuids()).thenReturn(java.util.Collections.singletonList(RETURN_VISIT_DATE));
		Obs obs = new Obs();
		obs.setUuid(uuid);
		obs.setPerson(encounter.getPatient());
		obs.setObsDatetime(groupObs().getObsDatetime());
		obs.setConcept(Fixtures.concept(RETURN_VISIT_DATE, "Return visit date", org.openmrs.ConceptDatatype.DATE_UUID));
		obs.setValueDatetime(Fixtures.date("2027-02-19T00:00:00.000+0200"));
		obs.setFormField("Bahmni", HivFollowUpConfig.DEFAULT_FORM_NAME + ".5/213-0");
		encounter.addObs(obs);
		return obs;
	}

	@Test
	public void formFieldOutsideTheSectionIsSentAsAStandaloneObservation() throws Exception {
		returnVisitDate("5e1c0a3b-1d7e-4a8e-9b0c-000000000213");

		List<Observation> observations = mapper.map(encounter);

		Observation visit = byConcept(observations, RETURN_VISIT_DATE);
		assertThat(visit.getStatus(), equalTo(Observation.ObservationStatus.FINAL));
		assertThat(visit.getValueDateTimeType().getPrecision(), equalTo(TemporalPrecisionEnum.DAY));
		assertThat(visit.getValueDateTimeType().getValueAsString(), equalTo("2027-02-19"));
		assertThat(byConcept(observations, BONOLO_GROUP).getHasMember(),
		    not(hasItem(new Reference("Observation/" + visit.getIdElement().getIdPart()))));
	}

	@Test
	public void formFieldIsNotSentWithoutABonoloHealthSection() throws Exception {
		returnVisitDate("5e1c0a3b-1d7e-4a8e-9b0c-000000000213");
		encounter.getAllObs(true).stream().filter(o -> BONOLO_GROUP.equals(o.getConcept().getUuid()))
		        .collect(Collectors.toList()).forEach(encounter::removeObs);

		assertThat(mapper.map(encounter), empty());
	}

	@Test
	public void voidedFormFieldIsRetracted() throws Exception {
		returnVisitDate("5e1c0a3b-1d7e-4a8e-9b0c-000000000213").setVoided(true);

		assertThat(byConcept(mapper.map(encounter), RETURN_VISIT_DATE).getStatus(),
		    equalTo(Observation.ObservationStatus.ENTEREDINERROR));
	}

	@Test
	public void ignoresObsOfOtherForms() {
		groupObs().setFormField("Bahmni", "Some Other Form.1/179-0");

		assertThat(mapper.map(encounter), empty());
		assertThat(mapper.hasFormObs(encounter), is(false));
	}

	@Test
	public void recognisesTheFormFromTheFormFieldPath() {
		assertThat(mapper.hasFormObs(encounter), is(true));
	}

	private Obs groupObs() {
		return encounter.getAllObs(true).stream().filter(o -> BONOLO_GROUP.equals(o.getConcept().getUuid()))
		        .findFirst().get();
	}

	private Obs memberObs(String conceptUuid) {
		return groupObs().getGroupMembers(true).stream().filter(o -> conceptUuid.equals(o.getConcept().getUuid()))
		        .findFirst().get();
	}
}
