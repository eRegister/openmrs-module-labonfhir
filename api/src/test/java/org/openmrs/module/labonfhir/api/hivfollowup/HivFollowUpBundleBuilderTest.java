package org.openmrs.module.labonfhir.api.hivfollowup;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Task;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Location;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.api.LocationService;
import org.openmrs.module.fhir2.api.FhirEncounterService;
import org.openmrs.module.fhir2.api.FhirLocationService;
import org.openmrs.module.fhir2.api.FhirMedicationService;
import org.openmrs.module.fhir2.api.FhirObservationService;
import org.openmrs.module.fhir2.api.FhirPatientService;
import org.openmrs.module.fhir2.api.FhirPractitionerService;
import org.openmrs.module.fhir2.api.FhirServiceRequestService;

/** Builds the bundles of the test patient's two follow-up encounters from the fixtures. */
public class HivFollowUpBundleBuilderTest {

	private static final String FACILITY = "cd7c66c4-0000-4000-8000-00000000fac1";

	private HivFollowUpBuilderHarness harness;

	/** The builder with real mappers and mocked FHIR2 services answering with the fixtures. */
	static final class HivFollowUpBuilderHarness {

		final HivFollowUpBundleBuilder builder = new HivFollowUpBundleBuilder();

		final FhirPatientService patientService = mock(FhirPatientService.class);

		final FhirEncounterService encounterService = mock(FhirEncounterService.class);

		final FhirPractitionerService practitionerService = mock(FhirPractitionerService.class);

		final FhirLocationService locationService = mock(FhirLocationService.class);

		final FhirObservationService observationService = mock(FhirObservationService.class);

		final FhirServiceRequestService serviceRequestService = mock(FhirServiceRequestService.class);

		final HivFollowUpConfig config = Fixtures.config();

		HivFollowUpBuilderHarness() throws Exception {
			ConceptCodings codings = new ConceptCodings(Fixtures.conceptTranslator());
			set("config", config);
			set("observationMapper", new BonoloObservationMapper(config, codings));
			set("serviceRequestMapper", new LabServiceRequestMapper(serviceRequestService, config));
			set("medicationRequestMapper",
			    new MedicationRequestMapper(mock(FhirMedicationService.class), codings, config));
			set("patientService", patientService);
			set("encounterService", encounterService);
			set("practitionerService", practitionerService);
			set("locationService", locationService);
			set("observationService", observationService);
			set("openmrsLocationService", mock(LocationService.class));
			set("fhirContext", Fixtures.FHIR);

			when(patientService.get(Fixtures.PATIENT))
			        .thenAnswer(i -> Fixtures.fhir(Patient.class, "fhir2-patient-e5f0fb7d.json"));
			when(encounterService.get(Fixtures.ENCOUNTER_LATEST))
			        .thenAnswer(i -> Fixtures.fhir(Encounter.class, "fhir2-encounter-9b150200.json"));
			when(encounterService.get(Fixtures.ENCOUNTER_VL)).thenAnswer(i -> {
				Encounter e = Fixtures.fhir(Encounter.class, "fhir2-encounter-9b150200.json");
				e.setId(Fixtures.ENCOUNTER_VL);
				return e;
			});
			when(encounterService.get(Fixtures.VISIT)).thenAnswer(i -> {
				Encounter visit = new Encounter();
				visit.setId(Fixtures.VISIT);
				visit.setSubject(new Reference("Patient/" + Fixtures.PATIENT));
				visit.addLocation().setLocation(new Reference("Location/" + Fixtures.ART_CLINIC));
				return visit;
			});
			when(practitionerService.get(Fixtures.PROVIDER)).thenAnswer(i -> {
				Practitioner p = new Practitioner();
				p.setId(Fixtures.PROVIDER);
				p.addName().setFamily("Man").addGiven("Super");
				return p;
			});
			when(locationService.get(Fixtures.ART_CLINIC)).thenAnswer(i -> {
				Location l = new Location();
				l.setId(Fixtures.ART_CLINIC);
				l.setName("ART Clinic");
				l.setPartOf(new Reference("Location/" + FACILITY));
				return l;
			});
			when(locationService.get(FACILITY)).thenAnswer(i -> {
				Location l = new Location();
				l.setId(FACILITY);
				l.setName("Leseli Medi Clinic");
				return l;
			});
			when(serviceRequestService.get(Fixtures.VL_ORDER))
			        .thenAnswer(i -> Fixtures.fhir(ServiceRequest.class, "fhir2-servicerequest-7348814c.json"));
			when(observationService.get(anyString())).thenAnswer(i -> {
				Observation o = new Observation();
				o.setId((String) i.getArguments()[0]);
				o.setStatus(Observation.ObservationStatus.FINAL);
				o.getCode().addCoding().setCode("supporting");
				o.setSubject(new Reference("Patient/" + Fixtures.PATIENT));
				return o;
			});
		}

		private void set(String name, Object value) throws Exception {
			Field field = HivFollowUpBundleBuilder.class.getDeclaredField(name);
			field.setAccessible(true);
			field.set(builder, value);
		}
	}

	@Before
	public void setUp() throws Exception {
		harness = new HivFollowUpBuilderHarness();
	}

	private static List<String> requestUrls(Bundle bundle) {
		return bundle.getEntry().stream().map(e -> e.getRequest().getUrl()).collect(Collectors.toList());
	}

	private static List<Reference> references(Bundle bundle) {
		return bundle.getEntry().stream().flatMap(
		    e -> Fixtures.FHIR.newTerser().getAllPopulatedChildElementsOfType(e.getResource(), Reference.class).stream())
		        .collect(Collectors.toList());
	}

	@Test
	public void latestEncounter_bundleHasBonoloObservationsAndSupportingResources() throws Exception {
		HivFollowUpBundleBuilder.Result result = harness.builder.build(Fixtures.encounter("encounter-9b150200.json"));

		assertThat(result.getSkipReason(), nullValue());
		Bundle bundle = result.getBundle();
		assertThat(bundle.getType(), equalTo(Bundle.BundleType.TRANSACTION));
		assertThat(requestUrls(bundle), hasItems("Patient", "Encounter/" + Fixtures.ENCOUNTER_LATEST,
		    "Encounter/" + Fixtures.VISIT, "Practitioner/" + Fixtures.PROVIDER, "Location/" + Fixtures.ART_CLINIC,
		    "Location/" + FACILITY, "Observation/81624aac-5be1-4fb5-9890-049ea9e78a8f"));
		// per encounter: the Viral Load is in encounter 857d7919, not here
		assertThat(requestUrls(bundle), not(hasItem("ServiceRequest/" + Fixtures.VL_ORDER)));
		assertThat(bundle.getEntry().stream().filter(e -> e.getResource() instanceof Observation).count(), equalTo(6L));
		assertThat(result.getWarnings(), empty());
	}

	@Test
	public void everyEntryIsPutByIdWithAUrnUuidFullUrl() throws Exception {
		Bundle bundle = harness.builder.build(Fixtures.encounter("encounter-9b150200.json")).getBundle();

		Set<String> fullUrls = new HashSet<>();
		for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
			if (entry.getResource() instanceof Patient) {
				continue; // found by eRegister ID instead: patientIsFoundByERegisterId
			}
			assertThat(entry.getRequest().getMethod(), equalTo(Bundle.HTTPVerb.PUT));
			assertThat(entry.getRequest().getUrl(),
			    equalTo(entry.getResource().fhirType() + "/" + entry.getResource().getIdElement().getIdPart()));
			assertThat(entry.getFullUrl(), equalTo("urn:uuid:" + entry.getResource().getIdElement().getIdPart()));
			assertThat(fullUrls.add(entry.getFullUrl()), is(true));
		}
	}

	@Test
	public void referencesInsideTheBundleUseTheUrnUuids() throws Exception {
		Bundle bundle = harness.builder.build(Fixtures.encounter("encounter-9b150200.json")).getBundle();

		Set<String> fullUrls = bundle.getEntry().stream().map(Bundle.BundleEntryComponent::getFullUrl)
		        .collect(Collectors.toSet());
		for (Reference reference : references(bundle)) {
			if (reference.hasReference()) {
				assertThat(reference.getReference(), startsWith("urn:uuid:"));
				assertThat(fullUrls, hasItem(reference.getReference()));
			}
		}
		Encounter encounter = (Encounter) bundle.getEntry().stream()
		        .filter(e -> Fixtures.ENCOUNTER_LATEST.equals(e.getResource().getIdElement().getIdPart())).findFirst()
		        .get().getResource();
		assertThat(encounter.getPartOf().getReference(), equalTo("urn:uuid:" + Fixtures.VISIT));
	}

	@Test
	public void addsIdentifiersAndKeepsOnlyAgreedPatientIdentifiers() throws Exception {
		Bundle bundle = harness.builder.build(Fixtures.encounter("encounter-9b150200.json")).getBundle();

		Patient patient = (Patient) bundle.getEntryFirstRep().getResource();
		assertThat(patient.getIdentifier().size(), equalTo(1));
		assertThat(patient.getIdentifierFirstRep().getSystem(),
		    equalTo("http://fhir.health.gov.ls/sid/eregister-id"));
		assertThat(patient.getIdentifierFirstRep().getValue(), equalTo("B2148000297/23"));

		for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
			Resource r = entry.getResource();
			if (r instanceof Encounter) {
				String system = ((Encounter) r).getIdentifierFirstRep().getSystem();
				assertThat(system, equalTo(r.getIdElement().getIdPart().equals(Fixtures.VISIT)
				        ? "http://fhir.health.gov.ls/sid/eregister-visit-uuid"
				        : "http://fhir.health.gov.ls/sid/eregister-encounter-uuid"));
			}
			if (r instanceof Practitioner) {
				assertThat(((Practitioner) r).getIdentifierFirstRep().getSystem(),
				    equalTo("http://fhir.health.gov.ls/sid/eregister-provider-uuid"));
			}
			assertThat(((org.hl7.fhir.r4.model.DomainResource) r).hasText(), is(false));
		}
	}

	@Test
	public void vlEncounter_includesServiceRequestAndItsSupportingObservationsButNotTheLabTask() throws Exception {
		when(harness.config.isIncludeOrders()).thenReturn(true);
		org.openmrs.Encounter encounter = Fixtures.encounter("encounter-857d7919.json");
		Fixtures.viralLoadOrder(encounter);

		HivFollowUpBundleBuilder.Result result = harness.builder.build(encounter);

		List<String> urls = requestUrls(result.getBundle());
		assertThat(urls, not(hasItem("Task/" + Fixtures.TASK)));
		assertThat(urls, hasItems("ServiceRequest/" + Fixtures.VL_ORDER,
		    // supportingInfo of the ServiceRequest (Current Regimen, VL Reason), fetched from FHIR2
		    "Observation/8ccd5617-f13f-4894-a758-d43935c59785", "Observation/4f85cf08-956e-42dd-a589-2dbb924e7b1f"));
		ServiceRequest request = (ServiceRequest) result.getBundle().getEntry().stream()
		        .filter(e -> e.getResource() instanceof ServiceRequest).findFirst().get().getResource();
		assertThat(request.getSubject().getReference(), equalTo("urn:uuid:" + Fixtures.PATIENT));
	}

	@Test
	public void byDefault_onlyTheBonoloHealthSectionIsSent_ordersGoThroughInt01AndTheLabPush() throws Exception {
		org.openmrs.Encounter encounter = Fixtures.encounter("encounter-857d7919.json");
		Fixtures.viralLoadOrder(encounter);

		List<String> urls = requestUrls(harness.builder.build(encounter).getBundle());

		assertThat(urls, not(hasItem("ServiceRequest/" + Fixtures.VL_ORDER)));
		assertThat(urls.stream().noneMatch(u -> u.startsWith("ServiceRequest") || u.startsWith("MedicationRequest")),
		    is(true));
		assertThat(urls.stream().anyMatch(u -> u.startsWith("Observation/")), is(true));
	}

	@Test
	public void patientIsFoundByERegisterId_neverWrittenUnderTheOpenMrsUuid() throws Exception {
		Bundle bundle = harness.builder.build(Fixtures.encounter("encounter-9b150200.json")).getBundle();

		Bundle.BundleEntryComponent patient = bundle.getEntry().stream()
		        .filter(e -> e.getResource() instanceof Patient).findFirst().get();
		assertThat(patient.getRequest().getMethod(), equalTo(Bundle.HTTPVerb.POST));
		assertThat(patient.getRequest().getUrl(), equalTo("Patient"));
		assertThat(patient.getRequest().getIfNoneExist(),
		    equalTo("identifier=http://fhir.health.gov.ls/sid/eregister-id|B2148000297/23"));
		assertThat(patient.getResource().getIdElement().hasIdPart(), is(false));
		// the Observations still point to it, through its fullUrl
		assertThat(references(bundle).stream().map(Reference::getReference).collect(Collectors.toList()),
		    hasItem(patient.getFullUrl()));
	}

	@Test
	public void skipsEncountersWithoutTheForm() throws Exception {
		org.openmrs.Encounter encounter = Fixtures.encounter("encounter-9b150200.json");
		encounter.getAllObs(true).forEach(o -> o.setFormField("Bahmni", "Other Form.1/1-0"));

		HivFollowUpBundleBuilder.Result result = harness.builder.build(encounter);

		assertThat(result.hasBundle(), is(false));
		assertThat(result.getSkipReason(), containsString("HIV Treatment and Care Follow Up 2026"));
	}

	@Test
	public void noCodingInTheBundleLacksASystem() throws Exception {
		when(harness.config.isIncludeOrders()).thenReturn(true);
		org.openmrs.Encounter encounter = Fixtures.encounter("encounter-857d7919.json");
		Fixtures.viralLoadOrder(encounter);
		Bundle bundle = harness.builder.build(encounter).getBundle();

		for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
			for (org.hl7.fhir.r4.model.Coding coding : Fixtures.FHIR.newTerser()
			        .getAllPopulatedChildElementsOfType(entry.getResource(), org.hl7.fhir.r4.model.Coding.class)) {
				assertThat(entry.getRequest().getUrl() + " coding " + coding.getCode(), coding.hasSystem(), is(true));
			}
		}
	}

	@Test
	public void sameUuidOnTwoTypesGetsDistinctFullUrls() {
		Observation a = new Observation();
		a.setId("11111111-1111-4111-8111-111111111111");
		Practitioner b = new Practitioner();
		b.setId("11111111-1111-4111-8111-111111111111");
		java.util.Map<String, Resource> resources = new java.util.LinkedHashMap<>();
		resources.put("Observation/" + a.getId(), a);
		resources.put("Practitioner/" + b.getId(), b);

		Bundle bundle = harness.builder.toTransaction(resources, new java.util.ArrayList<>());

		assertThat(bundle.getEntry().get(0).getFullUrl(), not(equalTo(bundle.getEntry().get(1).getFullUrl())));
	}

	@Test
	public void relativeKeyIgnoresContainedLogicalAndAbsoluteReferences() {
		assertThat(HivFollowUpBundleBuilder.relativeKey("Patient/abc"), equalTo("Patient/abc"));
		assertThat(HivFollowUpBundleBuilder.relativeKey("Patient/abc/_history/2"), equalTo("Patient/abc"));
		assertThat(HivFollowUpBundleBuilder.relativeKey("#spec"), nullValue());
		assertThat(HivFollowUpBundleBuilder.relativeKey("urn:uuid:abc"), nullValue());
		assertThat(HivFollowUpBundleBuilder.relativeKey("http://x/Patient/abc"), nullValue());
		assertThat(HivFollowUpBundleBuilder.relativeKey(null), nullValue());
	}
}
