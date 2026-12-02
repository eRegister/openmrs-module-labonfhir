package org.openmrs.module.labonfhir.api.hivfollowup;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Dosage;
import org.hl7.fhir.r4.model.Medication;
import org.hl7.fhir.r4.model.MedicationRequest;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Timing;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.CareSetting;
import org.openmrs.Concept;
import org.openmrs.ConceptMap;
import org.openmrs.ConceptReferenceTerm;
import org.openmrs.Drug;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.FreeTextDosingInstructions;
import org.openmrs.Order;
import org.openmrs.OrderFrequency;
import org.openmrs.Provider;
import org.openmrs.SimpleDosingInstructions;
import org.openmrs.module.fhir2.api.FhirMedicationService;
import org.openmrs.module.labonfhir.api.prescription.BonoloConcepts;

/**
 * The test patient has no drug orders (checked in drug_order on 2026-11-24, stopped and voided ones included), so
 * these orders are built here, following the OpenMRS model and Bahmni's flexible dosing JSON.
 */
public class MedicationRequestMapperTest {

	private static final String BASE = "http://fhir.health.gov.ls/sid/";

	private static final String ORDER_UUID = "0a000000-0000-4000-8000-000000000001";

	private static final String DRUG_UUID = "0b000000-0000-4000-8000-000000000002";

	private FhirMedicationService medicationService;

	private MedicationRequestMapper mapper;

	private Encounter encounter;

	private DrugOrder order;

	private Concept days;

	@Before
	public void setUp() throws Exception {
		medicationService = mock(FhirMedicationService.class);
		mapper = new MedicationRequestMapper(medicationService, new ConceptCodings(Fixtures.conceptTranslator()),
		        Fixtures.config());
		encounter = Fixtures.encounter("encounter-9b150200.json");

		days = Fixtures.coded("1072AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "Day(s)");
		ConceptReferenceTerm snomedDays = new ConceptReferenceTerm();
		snomedDays.setCode("258703001");
		ConceptMap map = new ConceptMap();
		map.setConceptReferenceTerm(snomedDays);
		map.setConcept(days);
		days.setConceptMappings(new java.util.HashSet<>(java.util.Collections.singletonList(map))); // no context needed

		order = drugOrder(ORDER_UUID, "ORD-700");
		encounter.addOrder(order);

		Medication medication = new Medication();
		medication.setId(DRUG_UUID);
		medication.getCode().addCoding(new Coding(null, "tld-concept", "TLD"));
		when(medicationService.get(DRUG_UUID)).thenReturn(medication);
	}

	private DrugOrder drugOrder(String uuid, String number) throws Exception {
		DrugOrder o = new DrugOrder();
		o.setUuid(uuid);
		Fixtures.setOrderNumber(o, number);
		o.setAction(Order.Action.NEW);
		o.setPatient((org.openmrs.Patient) encounter.getPatient());
		o.setEncounter(encounter);
		o.setVoided(false);
		Provider orderer = new Provider();
		orderer.setUuid(Fixtures.PROVIDER);
		o.setOrderer(orderer);
		o.setCareSetting(new CareSetting("Outpatient", null, CareSetting.CareSettingType.OUTPATIENT));
		o.setDateActivated(encounter.getEncounterDatetime());

		Drug drug = new Drug();
		drug.setUuid(DRUG_UUID);
		drug.setName("TDF/3TC/DTG 300/300/50mg");
		drug.setStrength("300/300/50mg");
		o.setDrug(drug);
		o.setConcept(Fixtures.coded("tld-concept", "TLD"));

		o.setDosingType(SimpleDosingInstructions.class);
		o.setDose(1.0);
		o.setDoseUnits(Fixtures.coded("1513AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "Tablet(s)"));
		OrderFrequency frequency = new OrderFrequency();
		frequency.setFrequencyPerDay(1.0);
		frequency.setConcept(Fixtures.coded("160862AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "Once a day"));
		o.setFrequency(frequency);
		o.setRoute(Fixtures.coded("160240AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "Oral"));
		o.setDuration(30);
		o.setDurationUnits(days);
		o.setQuantity(30.0);
		o.setQuantityUnits(Fixtures.coded("1513AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "Tablet(s)"));
		o.setNumRefills(2);
		o.setDosingInstructions("{\"instructions\":\"As directed\",\"additionalInstructions\":\"Take at night\"}");
		Calendar expires = Calendar.getInstance();
		expires.add(Calendar.DATE, 30);
		o.setAutoExpireDate(expires.getTime());
		return o;
	}

	private MedicationRequest request(Map<String, Resource> resources, String uuid) {
		return (MedicationRequest) resources.get("MedicationRequest/" + uuid);
	}

	private static String identifier(MedicationRequest request, String system) {
		return request.getIdentifier().stream().filter(i -> system.equals(i.getSystem())).map(i -> i.getValue())
		        .findFirst().orElse(null);
	}

	@Test
	public void mapsTheOrderHeader() {
		MedicationRequest request = request(mapper.map(encounter), ORDER_UUID);

		assertThat(identifier(request, BASE + "eregister-order-uuid"), equalTo(ORDER_UUID));
		assertThat(identifier(request, BASE + "eregister-order-number"), equalTo("ORD-700"));
		assertThat(request.getStatus(), equalTo(MedicationRequest.MedicationRequestStatus.ACTIVE));
		assertThat(request.getIntent(), equalTo(MedicationRequest.MedicationRequestIntent.ORDER));
		assertThat(request.getMedicationReference().getReference(), equalTo("Medication/" + DRUG_UUID));
		assertThat(request.getSubject().getReference(), equalTo("Patient/" + Fixtures.PATIENT));
		assertThat(request.getEncounter().getReference(), equalTo("Encounter/" + Fixtures.ENCOUNTER_LATEST));
		assertThat(request.getRequester().getReference(), equalTo("Practitioner/" + Fixtures.PROVIDER));
		assertThat(request.getAuthoredOn(), equalTo(encounter.getEncounterDatetime()));
		assertThat(request.getCategoryFirstRep().getCodingFirstRep().getCode(), equalTo("outpatient"));
		assertThat(request.getExtensionByUrl("http://fhir.health.gov.ls/eregister/StructureDefinition/order-action").getValue()
		        .primitiveValue(), equalTo("NEW"));
	}

	@Test
	public void mapsSimpleDosing() {
		Dosage dosage = request(mapper.map(encounter), ORDER_UUID).getDosageInstructionFirstRep();

		assertThat(dosage.getDoseAndRateFirstRep().getDoseQuantity().getValue().doubleValue(), equalTo(1.0));
		assertThat(dosage.getDoseAndRateFirstRep().getDoseQuantity().getUnit(), equalTo("Tablet(s)"));
		Timing.TimingRepeatComponent repeat = dosage.getTiming().getRepeat();
		assertThat(repeat.getFrequency(), equalTo(1));
		assertThat(repeat.getPeriod().intValue(), equalTo(1));
		assertThat(repeat.getPeriodUnit(), equalTo(Timing.UnitsOfTime.D));
		assertThat(repeat.getBoundsDuration().getCode(), equalTo("d"));
		assertThat(repeat.getBoundsDuration().getSystem(), equalTo("http://unitsofmeasure.org"));
		assertThat(dosage.getTiming().getCode().getCodingFirstRep().getDisplay(), equalTo("Once a day"));
		assertThat(dosage.getRoute().getText(), equalTo("Oral"));
		assertThat(dosage.getAdditionalInstructionFirstRep().getText(), equalTo("As directed"));
		assertThat(dosage.getPatientInstruction(), equalTo("Take at night"));
		assertThat(dosage.getText(), equalTo("1 Tablet(s), Oral, Once a day, for 30 Day(s). As directed"));
		assertThat(dosage.hasAsNeeded(), is(false));
	}

	@Test
	public void mapsDispenseRequest() {
		MedicationRequest.MedicationRequestDispenseRequestComponent dispense = request(mapper.map(encounter),
		    ORDER_UUID).getDispenseRequest();

		assertThat(dispense.getQuantity().getValue().doubleValue(), equalTo(30.0));
		assertThat(dispense.getQuantity().getUnit(), equalTo("Tablet(s)"));
		assertThat(dispense.getNumberOfRepeatsAllowed(), equalTo(2));
		assertThat(dispense.getExpectedSupplyDuration().getValue().intValue(), equalTo(30));
		assertThat(dispense.getExpectedSupplyDuration().getCode(), equalTo("d"));
		assertThat(dispense.getValidityPeriod().getStart(), equalTo(order.getDateActivated()));
		assertThat(dispense.getValidityPeriod().getEnd(), equalTo(order.getAutoExpireDate()));
	}

	@Test
	public void asNeededWithAndWithoutCondition() {
		order.setAsNeeded(true);
		assertThat(request(mapper.map(encounter), ORDER_UUID).getDosageInstructionFirstRep().getAsNeededBooleanType()
		        .getValue(), is(true));

		order.setAsNeededCondition("pain");
		CodeableConcept condition = request(mapper.map(encounter), ORDER_UUID).getDosageInstructionFirstRep()
		        .getAsNeededCodeableConcept();
		assertThat(condition.getText(), equalTo("pain"));
	}

	@Test
	public void bahmniVariableDosingBecomesOneDosagePerTimeOfDay() {
		order.setDose(null);
		order.setDosingInstructions("{\"morningDose\":1,\"afternoonDose\":0,\"eveningDose\":0.5,"
		        + "\"instructions\":\"After meals\"}");

		List<Dosage> dosages = request(mapper.map(encounter), ORDER_UUID).getDosageInstruction();

		assertThat(dosages, hasSize(2));
		assertThat(dosages.get(0).getTiming().getRepeat().getWhen().get(0).getValue(), equalTo(Timing.EventTiming.MORN));
		assertThat(dosages.get(0).getDoseAndRateFirstRep().getDoseQuantity().getValue(), equalTo(new BigDecimal("1.0")));
		assertThat(dosages.get(1).getTiming().getRepeat().getWhen().get(0).getValue(), equalTo(Timing.EventTiming.EVE));
		assertThat(dosages.get(1).getDoseAndRateFirstRep().getDoseQuantity().getValue(), equalTo(new BigDecimal("0.5")));
		assertThat(dosages.stream().map(Dosage::getSequence).collect(Collectors.toList()), contains(1, 2));
		assertThat(dosages.get(1).getAdditionalInstructionFirstRep().getText(), equalTo("After meals"));
	}

	@Test
	public void freeTextDosingGoesToText() {
		order.setDosingType(FreeTextDosingInstructions.class);
		order.setDose(null);
		order.setFrequency(null);
		order.setDosingInstructions("Two tablets at night for a week");

		Dosage dosage = request(mapper.map(encounter), ORDER_UUID).getDosageInstructionFirstRep();

		assertThat(dosage.getText(), equalTo("Two tablets at night for a week"));
		assertThat(dosage.hasDoseAndRate(), is(false));
		assertThat(dosage.hasTiming(), is(false));
	}

	@Test
	public void medicationComesFromFhir2WithDrugIdentifierAndConceptSystem() {
		Medication medication = (Medication) mapper.map(encounter).get("Medication/" + DRUG_UUID);

		assertThat(medication.getCode().getText(), equalTo("TDF/3TC/DTG 300/300/50mg"));
		assertThat(medication.getCode().getCodingFirstRep().getSystem(), equalTo(BonoloConcepts.SYSTEM_CONCEPT));
		assertThat(medication.getIdentifierFirstRep().getSystem(), equalTo(BASE + "eregister-drug-uuid"));
		assertThat(medication.getIdentifierFirstRep().getValue(), equalTo(DRUG_UUID));
	}

	@Test
	public void revisionLinksToThePreviousOrderAndStopsIt() throws Exception {
		DrugOrder revised = drugOrder("0a000000-0000-4000-8000-000000000003", "ORD-701");
		revised.setAction(Order.Action.REVISE);
		revised.setPreviousOrder(order);
		Fixtures.setDateStopped(order, new Date(System.currentTimeMillis() - 1000));
		encounter.addOrder(revised);

		Map<String, Resource> resources = mapper.map(encounter);

		MedicationRequest request = request(resources, revised.getUuid());
		assertThat(request.getPriorPrescription().getIdentifier().getValue(), equalTo(ORDER_UUID));
		assertThat(request.getPriorPrescription().getIdentifier().getSystem(), equalTo(BASE + "eregister-order-uuid"));
		assertThat(request.getPriorPrescription().hasReference(), is(false));
		assertThat(request(resources, ORDER_UUID).getStatus(), equalTo(MedicationRequest.MedicationRequestStatus.STOPPED));
	}

	@Test
	public void discontinueOrderIsNotARequestButStopsThePreviousOne() throws Exception {
		DrugOrder discontinue = drugOrder("0a000000-0000-4000-8000-000000000004", "ORD-702");
		discontinue.setAction(Order.Action.DISCONTINUE);
		discontinue.setPreviousOrder(order);
		discontinue.setOrderReason(Fixtures.coded("reason-uuid", "Side effects"));
		encounter.getOrders().clear();
		encounter.addOrder(discontinue);

		Map<String, Resource> resources = mapper.map(encounter);

		assertThat(resources, not(hasKey("MedicationRequest/" + discontinue.getUuid())));
		MedicationRequest stopped = request(resources, ORDER_UUID);
		assertThat(stopped.getStatus(), equalTo(MedicationRequest.MedicationRequestStatus.STOPPED));
		assertThat(stopped.getStatusReason().getText(), equalTo("Side effects"));
	}

	@Test
	public void voidedOrdersAreIgnoredAndExpiredOrdersAreCompleted() {
		order.setVoided(true);
		assertThat(mapper.map(encounter).isEmpty(), is(true));

		order.setVoided(false);
		order.setAutoExpireDate(new Date(System.currentTimeMillis() - 1000));
		assertThat(request(mapper.map(encounter), ORDER_UUID).getStatus(),
		    equalTo(MedicationRequest.MedicationRequestStatus.COMPLETED));
	}

	@Test
	public void hibernateProxyOfADrugOrderIsMapped() {
		Order proxy = mock(Order.class,
		    org.mockito.Mockito.withSettings().extraInterfaces(org.hibernate.proxy.HibernateProxy.class));
		org.hibernate.proxy.LazyInitializer initializer = mock(org.hibernate.proxy.LazyInitializer.class);
		when(((org.hibernate.proxy.HibernateProxy) proxy).getHibernateLazyInitializer()).thenReturn(initializer);
		when(initializer.getImplementation()).thenReturn(order);
		encounter.getOrders().clear();
		encounter.getOrders().add(proxy);

		assertThat(request(mapper.map(encounter), ORDER_UUID).getIdElement().getIdPart(), equalTo(ORDER_UUID));
	}

	@Test
	public void durationUnitsByNameWhenUnmapped() {
		assertThat(MedicationRequestMapper.ucumTimeCode(Fixtures.coded("x", "Week(s)")), equalTo("wk"));
		assertThat(MedicationRequestMapper.ucumTimeCode(Fixtures.coded("x", "Months")), equalTo("mo"));
		assertThat(MedicationRequestMapper.ucumTimeCode(Fixtures.coded("x", "Tablet(s)")), nullValue());
	}
}
