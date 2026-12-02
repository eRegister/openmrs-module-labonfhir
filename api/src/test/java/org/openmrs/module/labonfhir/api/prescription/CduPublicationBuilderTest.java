package org.openmrs.module.labonfhir.api.prescription;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmrs.module.labonfhir.api.prescription.PrescriptionBundleBuilderTest.concept;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import ca.uhn.fhir.context.FhirContext;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.MedicationRequest;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Task;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Drug;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.LocationAttribute;
import org.openmrs.LocationAttributeType;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Provider;
import org.openmrs.module.fhir2.api.FhirPatientService;
import org.openmrs.module.labonfhir.LabOnFhirConfig;

/** INT-01 of the Bonolo CDU IG (exchange.html), checked against the IG's profiles and its example on the server. */
public class CduPublicationBuilderTest {

	private static final String PATIENT_UUID = "11111111-0000-4000-8000-000000000001";

	private static final String ORDER_UUID = "33333333-0000-4000-8000-000000000003";

	private static final String MASERU_MALL = "e7bf3d40-3b35-464c-bac4-1f0d33401fb7";

	private static final String E_LOCKER_MASERU = "cfee8964-e9b0-4a09-8ad7-fb48bd643a46";

	private static final String PATIENT_IDENTIFIER_TYPE = "81433852-3f10-11e4-adec-0800271c1b75";

	private final CduPublicationBuilder builder = new CduPublicationBuilder();

	private final PrescriptionBundleBuilder prescriptions = mock(PrescriptionBundleBuilder.class);

	private final FhirPatientService patientService = mock(FhirPatientService.class);

	private final LabOnFhirConfig config = mock(LabOnFhirConfig.class);

	private final BonoloDirectory directory = mock(BonoloDirectory.class);

	private org.openmrs.Patient patient;

	private Encounter encounter;

	private DrugOrder order;

	private Obs regimen;

	private Obs pickup;

	private Date activated;

	@Before
	public void setUp() throws Exception {
		set("prescriptions", prescriptions);
		set("patientService", patientService);
		set("config", config);
		set("directory", directory);
		set("fhirContext", FhirContext.forR4());

		patient = new org.openmrs.Patient();
		patient.setUuid(PATIENT_UUID);
		when(prescriptions.isBonoloClient(patient)).thenReturn(true);
		when(patientService.get(PATIENT_UUID)).thenAnswer(i -> {
			Patient p = new Patient();
			p.setId(PATIENT_UUID);
			p.addIdentifier().setValue("B2148000057/23")
			        .setType(new CodeableConcept(new Coding().setCode(PATIENT_IDENTIFIER_TYPE)));
			p.addName().setFamily("EXAMPLE").addGiven("Test");
			return p;
		});

		org.openmrs.Location facility = new org.openmrs.Location();
		LocationAttributeType codeType = new LocationAttributeType();
		codeType.setUuid(BonoloConcepts.FACILITY_CODE_ATTRIBUTE_TYPE);
		LocationAttribute code = new LocationAttribute();
		code.setAttributeType(codeType);
		code.setValueReferenceInternal("B2148");
		facility.addAttribute(code);
		org.openmrs.Location clinic = new org.openmrs.Location();
		clinic.setParentLocation(facility);

		encounter = new Encounter();
		encounter.setUuid("22222222-0000-4000-8000-000000000002");
		encounter.setPatient(patient);
		encounter.setLocation(clinic);

		Drug drug = new Drug();
		drug.setConcept(concept("drug-concept", "TDF-3TC-DTG"));
		Person person = new Person();
		person.addName(new PersonName("Super", null, "Man"));
		Provider provider = new Provider();
		provider.setPerson(person);
		activated = new Date(1795000000000L);

		order = new DrugOrder();
		order.setUuid(ORDER_UUID);
		order.setAction(Order.Action.NEW);
		order.setPatient(patient);
		order.setEncounter(encounter);
		order.setDrug(drug);
		order.setOrderer(provider);
		order.setDateActivated(activated);
		order.setDose(1.0);
		order.setDoseUnits(concept("unit", "Tablet(s)"));
		order.setDuration(3);
		order.setDurationUnits(concept("months", "Month(s)"));
		encounter.setOrders(new HashSet<>(Collections.singletonList(order)));

		regimen = obs(BonoloConcepts.ART_REGIMEN);
		regimen.setValueCoded(concept("b3a88379-ae0d-4268-9097-a19b2557bdd7", "4j=TDF-3TC-DTG (TLD)"));
		Obs nextPickup = obs(BonoloConcepts.NEXT_PICKUP_DATE);
		nextPickup.setValueDatetime(new Date(1796000000000L));
		pickup = obs(E_LOCKER_MASERU);
		pickup.setValueCoded(concept(MASERU_MALL, "Maseru Mall"));
		encounter.setObs(new HashSet<>(Arrays.asList(regimen, nextPickup, pickup)));

		Map<String, String> codes = new LinkedHashMap<>();
		codes.put(MASERU_MALL, "501");
		when(config.getPickupPointCodes()).thenReturn(codes);
		when(config.getCduOrganizationCode()).thenReturn("1-LESOTHO-CDU");
		when(directory.organization("B2148")).thenReturn("Organization/B2148");
		when(directory.organization("1-LESOTHO-CDU")).thenReturn("Organization/1-LESOTHO-CDU");
		when(directory.pickupPoint("501")).thenReturn("Location/pup-501");
	}

	private Obs obs(String conceptUuid) {
		Obs obs = new Obs();
		obs.setConcept(concept(conceptUuid, conceptUuid));
		obs.setObsDatetime(new Date());
		obs.setPerson(patient);
		return obs;
	}

	private void set(String name, Object value) throws Exception {
		Field field = CduPublicationBuilder.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(builder, value);
	}

	private Bundle onlyBundle() {
		CduPublicationBuilder.Result result = builder.build(encounter);
		assertThat(result.getSkipReason(), nullValue());
		assertThat(result.getBundles(), hasSize(1));
		return result.getBundles().get(0);
	}

	@Test
	public void publishesPatientMedicationRequestAndTask_asConditionalPostsWithUrnUuids() {
		Bundle bundle = onlyBundle();

		assertThat(bundle.getType(), equalTo(Bundle.BundleType.TRANSACTION));
		List<String> types = bundle.getEntry().stream().map(e -> e.getResource().fhirType()).collect(Collectors.toList());
		assertThat(types, contains("Patient", "MedicationRequest", "Task"));
		List<String> ifNoneExist = bundle.getEntry().stream().map(e -> e.getRequest().getIfNoneExist())
		        .collect(Collectors.toList());
		assertThat(ifNoneExist, contains("identifier=http://fhir.health.gov.ls/sid/eregister-id|B2148000057/23",
		    "identifier=http://fhir.health.gov.ls/sid/eregister-order-uuid|" + ORDER_UUID,
		    "identifier=http://fhir.health.gov.ls/sid/cdu-fulfilment-task|" + ORDER_UUID));
		for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
			assertThat(entry.getRequest().getMethod(), equalTo(Bundle.HTTPVerb.POST));
			assertThat(entry.getRequest().getUrl(), equalTo(entry.getResource().fhirType()));
			assertThat(entry.getFullUrl().startsWith("urn:uuid:"), is(true));
			assertThat("server assigns ids", entry.getResource().hasIdElement() && entry.getResource().getIdElement().hasIdPart(), is(false));
		}
	}

	@Test
	public void medicationRequestMeetsBonoloMedicationRequest() {
		Bundle bundle = onlyBundle();
		MedicationRequest request = (MedicationRequest) bundle.getEntry().get(1).getResource();

		assertThat(request.getMeta().hasProfile(CduPublicationBuilder.PROFILE_MEDICATION_REQUEST), is(true));
		assertThat(((Reference) request.getExtensionByUrl(CduPublicationBuilder.EXT_PICKUP_POINT).getValue()).getReference(),
		    equalTo("Location/pup-501"));
		assertThat(((Reference) request.getExtensionByUrl(CduPublicationBuilder.EXT_ORIGINATING_FACILITY).getValue())
		        .getReference(),
		    equalTo("Organization/B2148"));
		assertThat(((DateType) request.getExtensionByUrl(CduPublicationBuilder.EXT_REQUESTED_PICKUP_DATE).getValue())
		        .getValueAsString().length(),
		    equalTo(10));
		assertThat(request.getIdentifierFirstRep().getValue(), equalTo(ORDER_UUID));
		assertThat(request.getIntent(), equalTo(MedicationRequest.MedicationRequestIntent.ORDER));
		assertThat(request.getCategoryFirstRep().getCodingFirstRep().getCode(), equalTo("ART"));
		Coding medication = request.getMedicationCodeableConcept().getCodingFirstRep();
		assertThat(medication.getSystem(), equalTo("http://fhir.health.gov.ls/bonolo-cdu/CodeSystem/art-regimen"));
		assertThat(medication.getCode(), equalTo("4j"));
		assertThat(medication.getDisplay(), equalTo("TDF/3TC/DTG")); // the IG's display, not eRegister's
		assertThat(request.getSubject().getReference(), equalTo(bundle.getEntry().get(0).getFullUrl()));
		assertThat(request.getAuthoredOn(), equalTo(activated));
		assertThat(request.getRequester().getDisplay(), equalTo("Super Man"));
		assertThat(request.getDispenseRequest().getExpectedSupplyDuration().getValue().intValue(), equalTo(90));
	}

	@Test
	public void taskMeetsCduFulfilmentTask() {
		Bundle bundle = onlyBundle();
		Task task = (Task) bundle.getEntry().get(2).getResource();

		assertThat(task.getMeta().hasProfile(CduPublicationBuilder.PROFILE_TASK), is(true));
		assertThat(task.getIdentifierFirstRep().getSystem(), equalTo(CduPublicationBuilder.SYSTEM_TASK));
		assertThat(task.getIdentifierFirstRep().getValue(), equalTo(ORDER_UUID));
		assertThat(task.getStatus(), equalTo(Task.TaskStatus.REQUESTED));
		assertThat(task.getIntent(), equalTo(Task.TaskIntent.ORDER));
		assertThat(task.getCode().getCodingFirstRep().getCode(), equalTo("fulfill"));
		assertThat(task.getFocus().getReference(), equalTo(bundle.getEntry().get(1).getFullUrl()));
		assertThat(task.getFor().getReference(), equalTo(bundle.getEntry().get(0).getFullUrl()));
		assertThat(task.getRequester().getReference(), equalTo("Organization/B2148"));
		assertThat(task.getOwner().getReference(), equalTo("Organization/1-LESOTHO-CDU"));
		assertThat(task.hasAuthoredOn() && task.hasLastModified(), is(true));
	}

	@Test
	public void patientIsBonoloPatientWithoutSystemlessCodings() {
		Patient published = (Patient) onlyBundle().getEntry().get(0).getResource();

		assertThat(published.getMeta().hasProfile("http://fhir.health.gov.ls/bonolo-cdu/StructureDefinition/bonolo-patient"),
		    is(true));
		published.getIdentifier().forEach(i -> i.getType().getCoding().forEach(c -> assertThat(c.hasSystem(), is(true))));
	}

	@Test
	public void regimenOutsideTheIgListIsNotPublished() {
		regimen.setValueCoded(concept("0327ee8b-7829-402c-adfc-49248e74454b", "4c=AZT-3TC-NVP"));

		assertThat(builder.build(encounter).getSkipReason(), containsString("not in the Bonolo IG art-regimen list"));
	}

	@Test
	public void otherDrugOrdersAreNotPublishedAsTheRegimen() {
		order.getDrug().setConcept(concept("ctx", "Cotrimoxazole"));

		assertThat(builder.build(encounter).getSkipReason(), containsString("no drug order of the encounter is the regimen"));
	}

	@Test
	public void pickupSiteWithoutACollectAndGoCodeIsNotPublished() {
		pickup.setValueCoded(concept("bb21afd5-ebba-4efb-b3e1-bd61e8c90c6f", "Pioneer Mall"));

		assertThat(builder.build(encounter).getSkipReason(), containsString("Pioneer Mall"));
	}

	@Test(expected = IllegalStateException.class)
	public void facilityMissingOnTheServer_failsSoItIsRetried() {
		when(directory.organization("B2148"))
		        .thenThrow(new IllegalStateException("Organization with identifier …|B2148 is not registered"));

		builder.build(encounter);
	}

	@Test
	public void regimenCodeComesFromTheAnswerName() {
		assertThat(CduPublicationBuilder.regimenCode("1j=TDF-3TC-DTG"), equalTo("1j"));
		assertThat(CduPublicationBuilder.regimenCode("4c=AZT-3TC-NVP"), nullValue());
		assertThat(CduPublicationBuilder.regimenCode("TDF/3TC/EFV-Paediatric"), nullValue());
	}
}
