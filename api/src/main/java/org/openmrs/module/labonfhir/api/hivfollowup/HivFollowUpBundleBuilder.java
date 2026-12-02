package org.openmrs.module.labonfhir.api.hivfollowup;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import ca.uhn.fhir.context.FhirContext;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.DomainResource;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Location;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.Task;
import org.openmrs.Visit;
import org.openmrs.api.LocationService;
import org.openmrs.module.fhir2.api.FhirEncounterService;
import org.openmrs.module.fhir2.api.FhirLocationService;
import org.openmrs.module.fhir2.api.FhirObservationService;
import org.openmrs.module.fhir2.api.FhirPatientService;
import org.openmrs.module.fhir2.api.FhirPractitionerService;
import org.openmrs.module.labonfhir.api.fhir.Codings;
import org.openmrs.module.labonfhir.api.fhir.Patients;
import org.openmrs.module.labonfhir.api.fhir.ServiceRequests;
import org.openmrs.module.labonfhir.api.prescription.PrescriptionBundleBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Builds one transaction Bundle per encounter of the "HIV Treatment and Care Follow Up 2026" form: Bonolo Health
 * Observations, lab ServiceRequests (with their existing Task), MedicationRequests and Medications, and the Patient,
 * Encounter (with the visit as parent Encounter, as FHIR2 models it), Practitioners and Locations they refer to.
 * <p>
 * Every entry has fullUrl urn:uuid:&lt;OpenMRS uuid&gt;; references inside the bundle use those urn:uuids. Entries
 * are PUT by id (Type/&lt;OpenMRS uuid&gt;), the way the lab and prescription pushes send the same resources to the
 * same server, so all three converge on one resource and resending never duplicates. Every resource also carries an
 * identifier with a stable system (see {@link IdentifierSystems}).
 */
@Component
public class HivFollowUpBundleBuilder {

	private static final Logger log = LoggerFactory.getLogger(HivFollowUpBundleBuilder.class);

	private static final Pattern UUID_PATTERN = Pattern
	        .compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	/** Types fetched from FHIR2 when something in the bundle refers to them. */
	private static final Set<String> FETCHABLE = new LinkedHashSet<>(
	        Arrays.asList("Practitioner", "Location", "Encounter", "Observation"));

	/** Entry order in the bundle (for readability; the server resolves references in any order). */
	private static final List<String> TYPE_ORDER = Arrays.asList("Patient", "Practitioner", "Location", "Encounter",
	    "Medication", "ServiceRequest", "Task", "MedicationRequest", "Observation");

	private static final int MAX_FETCHED = 50;

	@Autowired
	private HivFollowUpConfig config;

	@Autowired
	private BonoloObservationMapper observationMapper;

	@Autowired
	private LabServiceRequestMapper serviceRequestMapper;

	@Autowired
	private MedicationRequestMapper medicationRequestMapper;

	@Autowired
	private FhirPatientService patientService;

	@Autowired
	private FhirEncounterService encounterService;

	@Autowired
	private FhirPractitionerService practitionerService;

	@Autowired
	private FhirLocationService locationService;

	@Autowired
	private FhirObservationService observationService;

	@Autowired
	@Qualifier("locationService")
	private LocationService openmrsLocationService;

	@Autowired
	@Qualifier("fhirR4")
	private FhirContext fhirContext;

	/** Either a bundle to send, or the reason nothing is sent; plus warnings found while building. */
	public static final class Result {

		private final Bundle bundle;

		private final String skipReason;

		private final List<String> warnings;

		private Result(Bundle bundle, String skipReason, List<String> warnings) {
			this.bundle = bundle;
			this.skipReason = skipReason;
			this.warnings = warnings;
		}

		static Result skip(String reason) {
			return new Result(null, reason, Collections.emptyList());
		}

		public boolean hasBundle() {
			return bundle != null;
		}

		public Bundle getBundle() {
			return bundle;
		}

		public String getSkipReason() {
			return skipReason;
		}

		public List<String> getWarnings() {
			return warnings;
		}
	}

	public Result build(org.openmrs.Encounter encounter) {
		if (encounter == null || encounter.getVoided()) {
			return Result.skip("encounter missing or voided");
		}
		if (!observationMapper.hasFormObs(encounter)) {
			return Result.skip("encounter has no obs of the form '" + config.getFormName() + "'");
		}

		IdentifierSystems systems = config.getIdentifierSystems();
		Map<String, Resource> resources = new LinkedHashMap<>();
		List<String> warnings = new ArrayList<>();

		Patient patient = patientService.get(encounter.getPatient().getUuid());
		if (patient == null) {
			return Result.skip("FHIR2 returned no Patient " + encounter.getPatient().getUuid());
		}
		PrescriptionBundleBuilder.filterPatient(patient, encounter.getPatient());
		put(resources, patient);

		Encounter fhirEncounter = encounterService.get(encounter.getUuid());
		if (fhirEncounter == null) {
			return Result.skip("FHIR2 returned no Encounter " + encounter.getUuid());
		}
		put(resources, fhirEncounter);

		List<Observation> observations = observationMapper.map(encounter);
		boolean orders = config.isIncludeOrders();
		List<Resource> labRequests = orders ? serviceRequestMapper.map(encounter) : Collections.emptyList();
		Map<String, Resource> medications = orders ? medicationRequestMapper.map(encounter) : Collections.emptyMap();
		if (observations.isEmpty() && labRequests.isEmpty() && medications.isEmpty()) {
			return Result.skip(orders ? "no Bonolo Health answers, lab orders or drug orders to send"
			        : "no Bonolo Health answers to send");
		}
		labRequests.forEach(r -> put(resources, r));
		medications.values().forEach(r -> put(resources, r));
		observations.forEach(r -> put(resources, r));

		fetchReferenced(resources, patient.getIdElement().getIdPart(), warnings);
		decorate(resources, encounter, systems);

		Bundle bundle = toTransaction(resources, warnings);
		warnings.forEach(w -> log.warn("HIV follow-up bundle of encounter {}: {}", encounter.getUuid(), w));
		return new Result(bundle, null, warnings);
	}

	// --- Referenced resources

	/** Adds, from FHIR2, the Practitioners, Locations, Encounters and Observations the bundle refers to. */
	void fetchReferenced(Map<String, Resource> resources, String patientUuid, List<String> warnings) {
		Set<String> tried = new LinkedHashSet<>();
		int fetched = 0;
		boolean added = true;
		while (added) {
			added = false;
			for (String key : referencedKeys(resources.values())) {
				if (resources.containsKey(key) || !tried.add(key)) {
					continue;
				}
				String type = key.substring(0, key.indexOf('/'));
				String id = key.substring(key.indexOf('/') + 1);
				if (!FETCHABLE.contains(type)) {
					if (!("Patient".equals(type) && patientUuid.equals(id))) {
						warnings.add("reference to " + key + " is not in the bundle");
					}
					continue;
				}
				if (fetched >= MAX_FETCHED) {
					warnings.add("stopped fetching referenced resources at " + MAX_FETCHED + "; " + key + " not added");
					continue;
				}
				Resource resource = fetch(type, id);
				if (resource == null) {
					warnings.add("FHIR2 returned no " + key + "; reference left as is");
					continue;
				}
				resource.setId(id);
				put(resources, resource);
				fetched++;
				added = true;
			}
		}
	}

	private Resource fetch(String type, String id) {
		try {
			switch (type) {
				case "Practitioner":
					return practitionerService.get(id);
				case "Location":
					return locationService.get(id);
				case "Encounter":
					return encounterService.get(id);
				case "Observation":
					return observationService.get(id);
				default:
					return null;
			}
		}
		catch (Exception e) {
			log.warn("Could not read " + type + "/" + id + " from FHIR2", e);
			return null;
		}
	}

	/** Type/id of every relative literal reference in the resources (contained and logical references excluded). */
	Set<String> referencedKeys(java.util.Collection<Resource> resources) {
		Set<String> keys = new LinkedHashSet<>();
		for (Resource resource : resources) {
			for (Reference reference : fhirContext.newTerser().getAllPopulatedChildElementsOfType(resource,
			    Reference.class)) {
				String key = relativeKey(reference.getReference());
				if (key != null) {
					keys.add(key);
				}
			}
		}
		return keys;
	}

	/** "Type/id" for a relative reference (optionally with /_history), else null. */
	static String relativeKey(String reference) {
		if (reference == null || reference.startsWith("#") || reference.startsWith("urn:") || reference.contains("://")
		        || reference.contains("?")) {
			return null;
		}
		String[] parts = reference.split("/");
		if (parts.length < 2 || parts[0].isEmpty() || parts[1].isEmpty() || !Character.isUpperCase(parts[0].charAt(0))) {
			return null;
		}
		return parts[0] + "/" + parts[1];
	}

	// --- Identifiers and clean-up

	void decorate(Map<String, Resource> resources, org.openmrs.Encounter encounter, IdentifierSystems systems) {
		Visit visit = encounter == null ? null : encounter.getVisit();
		for (Resource resource : resources.values()) {
			if (resource instanceof DomainResource) {
				((DomainResource) resource).setText(null); // FHIR2's narrative links to the OpenMRS host
			}
			// after filterPatient, which reads the identifier-type codings: HAPI rejects codings without a system
			Codings.addMissingSystems(fhirContext, resource);
			// lastUpdated/versionId belong to the receiving server; keep FHIR2's tags (encounter vs visit)
			if (resource.hasMeta()) {
				resource.getMeta().setLastUpdatedElement(null).setVersionIdElement(null);
				if (resource.getMeta().isEmpty()) {
					resource.setMeta(null);
				}
			}
			String id = resource.getIdElement().getIdPart();
			if (resource instanceof Encounter) {
				Encounter e = (Encounter) resource;
				String system = visit != null && visit.getUuid().equals(id) ? systems.visitUuid() : systems.encounterUuid();
				e.setIdentifier(Identifiers.replaced(e.getIdentifier(), system, id));
			} else if (resource instanceof Practitioner) {
				Practitioner practitioner = (Practitioner) resource;
				practitioner.setIdentifier(Identifiers.replaced(practitioner.getIdentifier(), systems.practitionerUuid(), id));
			} else if (resource instanceof Location) {
				Location location = (Location) resource;
				location.setIdentifier(Identifiers.replaced(location.getIdentifier(), systems.locationUuid(), id));
				org.openmrs.Location omrs = openmrsLocationService.getLocationByUuid(id);
				String code = omrs == null ? null : PrescriptionBundleBuilder.facilityCode(omrs);
				if (code != null) {
					location.setIdentifier(Identifiers.replaced(location.getIdentifier(), systems.facilityCode(), code));
				}
			} else if (resource instanceof Observation) {
				Observation observation = (Observation) resource;
				if (observation.getIdentifier().stream().noneMatch(i -> systems.obsUuid().equals(i.getSystem()))) {
					observation.setIdentifier(Identifiers.replaced(observation.getIdentifier(), systems.obsUuid(), id));
				}
				ConceptCodings.addConceptSystem(observation.getCode());
				if (observation.hasValueCodeableConcept()) {
					ConceptCodings.addConceptSystem(observation.getValueCodeableConcept());
				}
				for (CodeableConcept category : observation.getCategory()) {
					ConceptCodings.addConceptSystem(category);
				}
			}
		}
	}

	// --- Bundle

	Bundle toTransaction(Map<String, Resource> resources, List<String> warnings) {
		List<Resource> ordered = new ArrayList<>(resources.values());
		ordered.sort(Comparator.comparingInt(r -> {
			int i = TYPE_ORDER.indexOf(r.fhirType());
			return i < 0 ? TYPE_ORDER.size() : i;
		}));

		Map<String, String> fullUrls = new LinkedHashMap<>();
		Set<String> used = new LinkedHashSet<>();
		for (Resource resource : ordered) {
			String key = key(resource);
			String id = resource.getIdElement().getIdPart();
			String uuid = UUID_PATTERN.matcher(id).matches() ? id.toLowerCase() : null;
			if (uuid == null || !used.add(uuid)) {
				// not a UUID, or the same UUID on two resource types: derive a stable one from Type/id
				uuid = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
				used.add(uuid);
			}
			fullUrls.put(key, "urn:uuid:" + uuid);
		}

		for (Resource resource : ordered) {
			for (Reference reference : fhirContext.newTerser().getAllPopulatedChildElementsOfType(resource,
			    Reference.class)) {
				String key = relativeKey(reference.getReference());
				if (key != null && fullUrls.containsKey(key)) {
					reference.setReference(fullUrls.get(key));
				}
			}
		}

		Bundle bundle = new Bundle();
		bundle.setType(Bundle.BundleType.TRANSACTION);
		for (Resource resource : ordered) {
			String key = key(resource);
			Bundle.BundleEntryComponent entry = bundle.addEntry().setFullUrl(fullUrls.get(key)).setResource(resource);
			String eRegisterId = resource instanceof Patient ? eRegisterId((Patient) resource) : null;
			if (eRegisterId != null) {
				// Found by eRegister ID, as INT-01 publishes it (the server may hold the patient under its own id):
				// a PUT Patient/<OpenMRS uuid> would create a second patient with the same eRegister ID
				resource.setIdElement(null);
				entry.getRequest().setMethod(Bundle.HTTPVerb.POST).setUrl("Patient")
				        .setIfNoneExist("identifier=" + Patients.EREGISTER_ID_SYSTEM + "|" + eRegisterId);
			} else {
				entry.getRequest().setMethod(Bundle.HTTPVerb.PUT).setUrl(key);
			}
		}
		return bundle;
	}

	private static String eRegisterId(Patient patient) {
		return patient.getIdentifier().stream().filter(i -> Patients.EREGISTER_ID_SYSTEM.equals(i.getSystem()))
		        .map(i -> i.getValue()).filter(v -> v != null && !v.trim().isEmpty()).findFirst().orElse(null);
	}

	private static void put(Map<String, Resource> resources, Resource resource) {
		resources.put(key(resource), resource);
	}

	static String key(Resource resource) {
		return resource.fhirType() + "/" + resource.getIdElement().getIdPart();
	}
}
