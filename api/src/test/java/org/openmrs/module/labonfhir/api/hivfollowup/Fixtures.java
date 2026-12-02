package org.openmrs.module.labonfhir.api.hivfollowup;

import static org.mockito.Matchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;

import ca.uhn.fhir.context.FhirContext;
import org.codehaus.jackson.JsonNode;
import org.codehaus.jackson.map.ObjectMapper;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.openmrs.CareSetting;
import org.openmrs.Concept;
import org.openmrs.ConceptDatatype;
import org.openmrs.ConceptName;
import org.openmrs.Encounter;
import org.openmrs.EncounterProvider;
import org.openmrs.EncounterRole;
import org.openmrs.Location;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.Patient;
import org.openmrs.Provider;
import org.openmrs.TestOrder;
import org.openmrs.Visit;
import org.openmrs.api.ConceptNameType;
import org.openmrs.module.fhir2.api.translators.ConceptTranslator;

/**
 * Builds OpenMRS objects from the JSON fixtures in src/test/resources/hivfollowup. The fixtures are the REST and
 * FHIR2 responses for the eRegister test patient "Test Laboratory" (B2148000297/23), fetched on 2026-11-24 and cut
 * down to what the mappers read.
 */
final class Fixtures {

	static final String PATIENT = "e5f0fb7d-ae56-4d25-a57d-b2bf1a28ae5c";

	static final String VISIT = "06fb391c-dcc0-4bdb-85ff-d651e9533527";

	static final String ENCOUNTER_LATEST = "9b150200-d047-436f-a08f-0a02b3a9a372";

	static final String ENCOUNTER_VL = "857d7919-956c-40c0-93d5-f6ac8c0ddf96";

	static final String PROVIDER = "c1c26908-3f10-11e4-adec-0800271c1b75";

	static final String ART_CLINIC = "6e38e9c6-8dad-4afe-9516-13d2243cd5c4";

	static final String VL_ORDER = "7348814c-5f8c-44ea-bf0c-c35bea508022";

	static final String VL_CONCEPT = "92d73e24-122e-4f3e-8447-fb972f01b617";

	static final String TASK = "f50b3bc9-12e9-430c-92c3-b7bb8c018977";

	static final String BONOLO_GROUP = "887d6e74-5bda-4dbc-b011-8debcf16abcf";

	static final String TYPE_OF_VISIT = "b852cc59-30d0-4ac4-b793-778cb36f2922";

	static final String LOCKER_TYPE = "c128a7a7-45e9-4313-a49a-75b67b060456";

	static final String DISTRICT = "79186178-1fed-4645-9d12-bfac0956ac56";

	static final String E_LOCKER_MASERU = "cfee8964-e9b0-4a09-8ad7-fb48bd643a46";

	static final String NEXT_COLLECTION_DATE = "9f2696bd-9c81-4ee8-9844-e6c77cd19e03";

	static final String DAYS_TILL_COLLECTION = "4e9024a3-fe68-4847-bdde-838d67f9c4b4";

	static final String ALLERGIES = "0ddc8607-586a-4beb-bd78-c22f45a08054";

	static final String MASERU_MALL = "e7bf3d40-3b35-464c-bac4-1f0d33401fb7";

	static final FhirContext FHIR = FhirContext.forR4();

	private static final ObjectMapper JSON = new ObjectMapper();

	private Fixtures() {
	}

	static JsonNode json(String name) throws Exception {
		try (InputStream in = Fixtures.class.getResourceAsStream("/hivfollowup/" + name)) {
			if (in == null) {
				throw new IllegalArgumentException("No fixture " + name);
			}
			return JSON.readTree(in);
		}
	}

	static <T extends IBaseResource> T fhir(Class<T> type, String name) throws Exception {
		try (InputStream in = Fixtures.class.getResourceAsStream("/hivfollowup/" + name)) {
			return FHIR.newJsonParser().parseResource(type, in);
		}
	}

	/** Text of a node, null when missing or JSON null (codehaus JsonNode has no asText(default)). */
	static String text(JsonNode node) {
		return node == null || node.isMissingNode() || node.isNull() ? null : node.asText();
	}

	static Date date(String value) throws Exception {
		return value == null ? null : new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ").parse(value);
	}

	static Concept concept(String uuid, String name, String datatypeUuid) {
		Concept concept = new Concept();
		concept.setUuid(uuid);
		ConceptName conceptName = new ConceptName(name, Locale.ENGLISH);
		conceptName.setConceptNameType(ConceptNameType.FULLY_SPECIFIED);
		conceptName.setLocalePreferred(true);
		concept.setNames(new HashSet<>(Collections.singletonList(conceptName)));
		ConceptDatatype datatype = new ConceptDatatype();
		datatype.setUuid(datatypeUuid);
		// ConceptDatatype.isDate() etc. compare the HL7 abbreviation
		if (ConceptDatatype.CODED_UUID.equals(datatypeUuid)) {
			datatype.setHl7Abbreviation(ConceptDatatype.CODED);
		} else if (ConceptDatatype.NUMERIC_UUID.equals(datatypeUuid)) {
			datatype.setHl7Abbreviation(ConceptDatatype.NUMERIC);
		} else if (ConceptDatatype.DATE_UUID.equals(datatypeUuid)) {
			datatype.setHl7Abbreviation(ConceptDatatype.DATE);
		} else if (ConceptDatatype.TEXT_UUID.equals(datatypeUuid)) {
			datatype.setHl7Abbreviation(ConceptDatatype.TEXT);
		} else {
			datatype.setHl7Abbreviation("ZZ"); // N/A
		}
		concept.setDatatype(datatype);
		return concept;
	}

	static Concept coded(String uuid, String name) {
		return concept(uuid, name, ConceptDatatype.CODED_UUID);
	}

	/** The encounter from a REST fixture: patient, visit, location, providers, the Bonolo obs and the lab orders. */
	static Encounter encounter(String name) throws Exception {
		JsonNode json = json(name);
		Patient patient = new Patient();
		patient.setUuid(json.path("patient").path("uuid").asText());

		Encounter encounter = new Encounter();
		encounter.setUuid(json.path("uuid").asText());
		encounter.setEncounterDatetime(date(json.path("encounterDatetime").asText()));
		encounter.setPatient(patient);
		encounter.setVoided(false);

		Visit visit = new Visit();
		visit.setUuid(json.path("visit").path("uuid").asText());
		encounter.setVisit(visit);

		Location location = new Location();
		location.setUuid(json.path("location").path("uuid").asText());
		location.setName(json.path("location").path("display").asText());
		encounter.setLocation(location);

		EncounterRole role = new EncounterRole();
		for (JsonNode p : json.path("encounterProviders")) {
			Provider provider = new Provider();
			provider.setUuid(p.path("provider").path("uuid").asText());
			EncounterProvider encounterProvider = new EncounterProvider();
			encounterProvider.setEncounter(encounter);
			encounterProvider.setProvider(provider);
			encounterProvider.setEncounterRole(role);
			encounterProvider.setVoided(false);
			encounter.getEncounterProviders().add(encounterProvider);
		}

		for (JsonNode o : json.path("obs")) {
			encounter.addObs(obs(o, patient));
		}
		return encounter;
	}

	private static Obs obs(JsonNode json, Patient patient) throws Exception {
		Obs obs = new Obs();
		obs.setUuid(json.path("uuid").asText());
		obs.setPerson(patient);
		obs.setObsDatetime(date(json.path("obsDatetime").asText()));
		obs.setVoided(json.path("voided").asBoolean(false));
		String path = text(json.path("formFieldPath"));
		if (path != null) {
			obs.setFormField("Bahmni", path);
		}
		String conceptUuid = json.path("concept").path("uuid").asText();
		String conceptName = json.path("concept").path("display").asText();
		JsonNode value = json.path("value");
		if (json.has("groupMembers")) {
			obs.setConcept(concept(conceptUuid, conceptName, ConceptDatatype.N_A_UUID));
			for (JsonNode member : json.path("groupMembers")) {
				obs.addGroupMember(obs(member, patient));
			}
		} else if (value.isObject()) {
			obs.setConcept(coded(conceptUuid, conceptName));
			obs.setValueCoded(coded(value.path("uuid").asText(), value.path("display").asText()));
		} else if (value.isNumber()) {
			obs.setConcept(concept(conceptUuid, conceptName, ConceptDatatype.NUMERIC_UUID));
			obs.setValueNumeric(value.asDouble());
		} else if (value.isTextual() && value.asText().matches("\\d{4}-\\d{2}-\\d{2}T.*")) {
			obs.setConcept(concept(conceptUuid, conceptName, ConceptDatatype.DATE_UUID));
			obs.setValueDatetime(date(value.asText()));
		} else {
			obs.setConcept(concept(conceptUuid, conceptName, ConceptDatatype.TEXT_UUID));
			obs.setValueText(text(value));
		}
		return obs;
	}

	/** The Viral Load test order from the REST fixture, added to the encounter. */
	static TestOrder viralLoadOrder(Encounter encounter) throws Exception {
		JsonNode json = json("order-7348814c.json");
		TestOrder order = new TestOrder();
		order.setUuid(json.path("uuid").asText());
		setOrderNumber(order, json.path("orderNumber").asText());
		order.setAction(Order.Action.valueOf(json.path("action").asText()));
		order.setDateActivated(date(json.path("dateActivated").asText()));
		order.setAutoExpireDate(date(text(json.path("autoExpireDate"))));
		order.setConcept(coded(json.path("concept").path("uuid").asText(), json.path("concept").path("display").asText()));
		Provider orderer = new Provider();
		orderer.setUuid(json.path("orderer").path("uuid").asText());
		order.setOrderer(orderer);
		CareSetting careSetting = new CareSetting("Outpatient", null, CareSetting.CareSettingType.OUTPATIENT);
		careSetting.setUuid(json.path("careSetting").path("uuid").asText());
		order.setCareSetting(careSetting);
		order.setPatient((Patient) encounter.getPatient());
		order.setEncounter(encounter);
		order.setVoided(false);
		encounter.addOrder(order);
		return order;
	}

	/** Order.setDateStopped is not public in OpenMRS 2.0. */
	static void setDateStopped(Order order, Date date) throws Exception {
		java.lang.reflect.Field field = Order.class.getDeclaredField("dateStopped");
		field.setAccessible(true);
		field.set(order, date);
	}

	static void setOrderNumber(Order order, String number) throws Exception {
		java.lang.reflect.Field field = Order.class.getDeclaredField("orderNumber");
		field.setAccessible(true);
		field.set(order, number);
	}

	/**
	 * A ConceptTranslator like FHIR2's: the concept UUID coding without a system, plus LOINC 20447-9 for the Viral
	 * Load (its mapping on eRegister).
	 */
	static ConceptTranslator conceptTranslator() {
		ConceptTranslator translator = mock(ConceptTranslator.class);
		when(translator.toFhirResource(any(Concept.class))).thenAnswer(invocation -> {
			Concept concept = (Concept) invocation.getArguments()[0];
			String name = concept.getName(Locale.ENGLISH) == null ? null : concept.getName(Locale.ENGLISH).getName();
			CodeableConcept cc = new CodeableConcept().addCoding(new Coding(null, concept.getUuid(), name)).setText(name);
			if (VL_CONCEPT.equals(concept.getUuid())) {
				cc.addCoding(new Coding("http://loinc.org", "20447-9", name));
			}
			return cc;
		});
		return translator;
	}

	static HivFollowUpConfig config() {
		HivFollowUpConfig config = mock(HivFollowUpConfig.class);
		when(config.getFormName()).thenReturn(HivFollowUpConfig.DEFAULT_FORM_NAME);
		when(config.getBonoloGroupConceptUuid()).thenReturn(HivFollowUpConfig.DEFAULT_BONOLO_GROUP);
		when(config.getBonoloFieldUuids()).thenReturn(HivFollowUpConfig.splitList(HivFollowUpConfig.DEFAULT_BONOLO_FIELDS));
		when(config.getObservationCategory())
		        .thenReturn(HivFollowUpConfig.parseCategory(HivFollowUpConfig.DEFAULT_OBSERVATION_CATEGORY));
		when(config.getIdentifierSystems())
		        .thenReturn(new IdentifierSystems(HivFollowUpConfig.DEFAULT_IDENTIFIER_SYSTEM_BASE));
		when(config.getLabTestConceptUuids()).thenReturn(java.util.Arrays.asList(
		    "160046AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "165254AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", VL_CONCEPT));
		return config;
	}
}
