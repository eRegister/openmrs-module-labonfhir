package org.openmrs.module.labonfhir.api.prescription;

import static org.openmrs.module.labonfhir.api.prescription.BonoloConcepts.ART_REGIMEN;
import static org.openmrs.module.labonfhir.api.prescription.BonoloConcepts.NEXT_PICKUP_DATE;
import static org.openmrs.module.labonfhir.api.prescription.BonoloConcepts.PICKUP_QUESTIONS;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Map;
import java.util.stream.Collectors;

import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Duration;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.MedicationRequest;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Task;
import org.openmrs.Concept;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.Provider;
import org.openmrs.module.fhir2.api.FhirPatientService;
import org.openmrs.module.labonfhir.LabOnFhirConfig;
import org.openmrs.module.labonfhir.api.fhir.Codings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * INT-01 of the Bonolo Health CDU FHIR IG (exchange.html): eRegister publishes a prescription as one transaction
 * Bundle holding the Patient (bonolo-patient), the MedicationRequest (bonolo-medication-request) and the CDU
 * fulfilment Task (cdu-fulfilment-task). Each entry is a POST with a urn:uuid fullUrl and an ifNoneExist on its
 * business identifier, so a re-send never creates duplicates; the server assigns the ids. One bundle per ART drug
 * order of the encounter; the Task identifier is the order UUID.
 * <p>
 * The Bonolo Health answers recorded in the same encounter become the MedicationRequest's data: the ART regimen
 * (its "1j=..." code), the requested pickup date and the pickup point. Facility and CDU Organizations and the pickup
 * Location are master data of the Bonolo server, found by identifier ({@link BonoloDirectory}).
 */
@Component
public class CduPublicationBuilder {

	private static final Logger log = LoggerFactory.getLogger(CduPublicationBuilder.class);

	static final String IG = "http://fhir.health.gov.ls/bonolo-cdu/";

	public static final String PROFILE_MEDICATION_REQUEST = IG + "StructureDefinition/bonolo-medication-request";

	public static final String PROFILE_TASK = IG + "StructureDefinition/cdu-fulfilment-task";

	static final String EXT_PICKUP_POINT = IG + "StructureDefinition/pickup-point";

	static final String EXT_REQUESTED_PICKUP_DATE = IG + "StructureDefinition/requested-pickup-date";

	static final String EXT_ORIGINATING_FACILITY = IG + "StructureDefinition/originating-facility";

	static final String SYSTEM_ART_REGIMEN = IG + "CodeSystem/art-regimen";

	static final String SYSTEM_PROGRAMME = IG + "CodeSystem/cdu-programme";

	public static final String SYSTEM_EREGISTER_ID = "http://fhir.health.gov.ls/sid/eregister-id";

	public static final String SYSTEM_ORDER_UUID = "http://fhir.health.gov.ls/sid/eregister-order-uuid";

	public static final String SYSTEM_TASK = "http://fhir.health.gov.ls/sid/cdu-fulfilment-task";

	/** The art-regimen CodeSystem of IG 0.3.0 (code -> display), read from the Bonolo server on 2026-11-24. */
	static final Map<String, String> ART_REGIMENS;

	static {
		Map<String, String> r = new LinkedHashMap<>();
		r.put("1j", "TDF/3TC/DTG");
		r.put("1k", "ABC/3TC/DTG");
		r.put("1m", "AZT/3TC/DTG");
		r.put("1n", "TDF/3TC/LPV/r");
		r.put("1p", "ABC/3TC/LPV/r");
		r.put("1q", "AZT/3TC/LPV/r");
		r.put("2c", "AZT/3TC/LPV/r");
		r.put("2d", "TDF/3TC/LPV/r");
		r.put("2g", "ABC/3TC/LPV/r");
		r.put("2i", "AZT/3TC/TDF/LPV/r");
		r.put("2j", "TDF/3TC/DRV/r");
		r.put("2k", "ABC/3TC/DRV/r");
		r.put("2l", "AZT/3TC/DRV/r");
		r.put("2m", "TDF/3TC/RAL");
		r.put("2n", "AZT/3TC/RAL");
		r.put("2o", "ABC/3TC/RAL");
		r.put("2p", "TDF/3TC/DTG");
		r.put("2s", "AZT/3TC/TDF/DTG");
		r.put("4g", "AZT/3TC/LPV/r");
		r.put("4h", "ABC/3TC/LPV/r");
		r.put("4j", "TDF/3TC/DTG");
		r.put("4l", "AZT/3TC/DTG");
		r.put("5f", "AZT/3TC/DTG");
		r.put("5g", "AZT/3TC/ATV/r");
		ART_REGIMENS = Collections.unmodifiableMap(r);
	}

	@Autowired
	private PrescriptionBundleBuilder prescriptions;

	@Autowired
	private FhirPatientService patientService;

	@Autowired
	private LabOnFhirConfig config;

	@Autowired
	private BonoloDirectory directory;

	@Autowired
	@org.springframework.beans.factory.annotation.Qualifier("fhirR4")
	private ca.uhn.fhir.context.FhirContext fhirContext;

	/** The bundles to publish (one per ART drug order), or the reason nothing is published. */
	public static final class Result {

		private final List<Bundle> bundles;

		private final String skipReason;

		private Result(List<Bundle> bundles, String skipReason) {
			this.bundles = bundles;
			this.skipReason = skipReason;
		}

		static Result skip(String reason) {
			return new Result(Collections.emptyList(), reason);
		}

		public List<Bundle> getBundles() {
			return bundles;
		}

		public boolean hasBundles() {
			return !bundles.isEmpty();
		}

		public String getSkipReason() {
			return skipReason;
		}
	}

	/**
	 * @throws IllegalStateException when the Bonolo server lacks the facility, CDU or pickup point: the caller
	 *             records it for retry
	 */
	public Result build(Encounter encounter) {
		if (encounter == null || encounter.getVoided()) {
			return Result.skip("encounter missing or voided");
		}
		List<DrugOrder> lines = PrescriptionBundleBuilder.prescriptionLines(encounter).stream()
		        .filter(o -> o.getDateStopped() == null).collect(Collectors.toList());
		if (lines.isEmpty()) {
			return Result.skip("no active drug orders in encounter");
		}
		org.openmrs.Patient omrsPatient = encounter.getPatient();
		if (!prescriptions.isBonoloClient(omrsPatient)) {
			return Result.skip("patient is not a Bonolo Health client");
		}

		// The Bonolo answers must be recorded in the same encounter as the drug orders; older values are never used
		List<Obs> obs = encounter.getAllObs(false).stream().filter(o -> !o.getVoided()).collect(Collectors.toList());
		Optional<Obs> regimen = find(obs, ART_REGIMEN).filter(o -> o.getValueCoded() != null);
		Optional<Obs> nextPickup = find(obs, NEXT_PICKUP_DATE).filter(o -> o.getValueDatetime() != null);
		Optional<Obs> pickupSite = obs.stream()
		        .filter(o -> o.getConcept() != null && PICKUP_QUESTIONS.containsKey(o.getConcept().getUuid()))
		        .filter(o -> o.getValueCoded() != null).findFirst();
		List<String> missing = new ArrayList<>();
		if (!regimen.isPresent()) {
			missing.add("regimen");
		}
		if (!nextPickup.isPresent()) {
			missing.add("next pickup date");
		}
		if (!pickupSite.isPresent()) {
			missing.add("pickup point");
		}
		if (!missing.isEmpty()) {
			return Result.skip("waiting for Bonolo answers in the same encounter: " + String.join(", ", missing));
		}

		String regimenName = PrescriptionBundleBuilder.conceptName(regimen.get().getValueCoded());
		String regimenCode = regimenCode(regimenName);
		if (regimenCode == null) {
			return Result.skip("regimen '" + regimenName + "' is not in the Bonolo IG art-regimen list");
		}
		List<DrugOrder> artLines = lines.stream().filter(o -> sameRegimen(regimenName, o)).collect(Collectors.toList());
		if (artLines.isEmpty()) {
			return Result.skip("no drug order of the encounter is the regimen '" + regimenName + "'");
		}

		Concept site = pickupSite.get().getValueCoded();
		String pickupCode = config.getPickupPointCodes().get(site.getUuid());
		if (pickupCode == null) {
			return Result.skip("pickup site '" + PrescriptionBundleBuilder.conceptName(site) + "' (" + site.getUuid()
			        + ") has no Collect & Go code in " + LabOnFhirConfig.GP_PICKUP_POINT_CODES);
		}
		String facilityCode = PrescriptionBundleBuilder
		        .facilityCode(PrescriptionBundleBuilder.facilityOf(encounter.getLocation()));
		if (facilityCode == null) {
			return Result.skip("facility of encounter location has no IdentifierSourceName code");
		}

		Patient patient = patientService.get(omrsPatient.getUuid());
		if (patient == null) {
			return Result.skip("FHIR2 returned no Patient " + omrsPatient.getUuid());
		}
		PrescriptionBundleBuilder.filterPatient(patient, omrsPatient);
		String eRegisterId = patient.getIdentifier().stream().filter(i -> SYSTEM_EREGISTER_ID.equals(i.getSystem()))
		        .map(Identifier::getValue).findFirst().orElse(null);
		if (eRegisterId == null) {
			return Result.skip("patient has no eRegister ID");
		}

		// Master data on the Bonolo server; throws when missing, so the prescription is retried once it is there
		String facility = directory.organization(facilityCode);
		String cdu = directory.organization(config.getCduOrganizationCode());
		String pickupPoint = directory.pickupPoint(pickupCode);

		List<Bundle> bundles = new ArrayList<>();
		for (DrugOrder order : artLines) {
			Bundle bundle = new Bundle();
			bundle.setType(Bundle.BundleType.TRANSACTION);
			String patientUrl = "urn:uuid:" + omrsPatient.getUuid();
			String requestUrl = "urn:uuid:" + order.getUuid();

			Patient published = patient.copy();
			published.setIdElement(null); // the server assigns ids
			published.getMeta().setVersionIdElement(null).setLastUpdatedElement(null);
			published.setText(null);
			Codings.addMissingSystems(fhirContext, published); // identifier types without a system: refused
			post(bundle, published, patientUrl, "identifier=" + SYSTEM_EREGISTER_ID + "|" + eRegisterId);

			MedicationRequest request = medicationRequest(order, patientUrl, regimenCode, regimenName,
			    nextPickup.get().getValueDatetime(), pickupPoint, facility);
			post(bundle, request, requestUrl, "identifier=" + SYSTEM_ORDER_UUID + "|" + order.getUuid());

			Task task = task(order, patientUrl, requestUrl, facility, cdu);
			post(bundle, task, "urn:uuid:" + taskUuid(order), "identifier=" + SYSTEM_TASK + "|" + order.getUuid());
			bundles.add(bundle);
		}
		return new Result(bundles, null);
	}

	MedicationRequest medicationRequest(DrugOrder order, String patientUrl, String regimenCode, String regimenName,
	        Date requestedPickup, String pickupPoint, String facility) {
		MedicationRequest request = new MedicationRequest();
		request.getMeta().addProfile(PROFILE_MEDICATION_REQUEST);
		request.addExtension(EXT_PICKUP_POINT, new Reference(pickupPoint));
		request.addExtension(EXT_REQUESTED_PICKUP_DATE, new DateType(requestedPickup, TemporalPrecisionEnum.DAY));
		request.addExtension(EXT_ORIGINATING_FACILITY, new Reference(facility));
		request.addIdentifier().setSystem(SYSTEM_ORDER_UUID).setValue(order.getUuid());
		request.setStatus(MedicationRequest.MedicationRequestStatus.ACTIVE);
		request.setIntent(MedicationRequest.MedicationRequestIntent.ORDER);
		request.addCategory().addCoding(new Coding(SYSTEM_PROGRAMME, "ART", "Antiretroviral therapy"));
		request.setMedication(
		    new CodeableConcept().addCoding(new Coding(SYSTEM_ART_REGIMEN, regimenCode, ART_REGIMENS.get(regimenCode))));
		request.setSubject(new Reference(patientUrl));
		request.setAuthoredOn(order.getDateActivated());
		String requester = requesterName(order.getOrderer());
		if (requester != null) {
			request.setRequester(new Reference().setDisplay(requester));
		}
		PrescriptionBundleBuilder.DosageText text = PrescriptionBundleBuilder.dosageText(order);
		if (text.text != null) {
			request.addDosageInstruction().setPatientInstruction(text.text);
		}
		Integer days = supplyDays(order);
		if (days != null) {
			request.getDispenseRequest().setExpectedSupplyDuration((Duration) new Duration().setValue(days)
			        .setUnit("days").setSystem("http://unitsofmeasure.org").setCode("d"));
		}
		return request;
	}

	static Task task(DrugOrder order, String patientUrl, String requestUrl, String facility, String cdu) {
		Task task = new Task();
		task.getMeta().addProfile(PROFILE_TASK);
		task.addIdentifier().setSystem(SYSTEM_TASK).setValue(order.getUuid());
		task.setStatus(Task.TaskStatus.REQUESTED);
		task.setIntent(Task.TaskIntent.ORDER);
		task.setCode(new CodeableConcept().addCoding(new Coding("http://hl7.org/fhir/CodeSystem/task-code", "fulfill", null)));
		task.setFocus(new Reference(requestUrl));
		task.setFor(new Reference(patientUrl));
		task.setAuthoredOn(order.getDateActivated());
		task.setLastModified(order.getDateActivated());
		task.setRequester(new Reference(facility));
		task.setOwner(new Reference(cdu));
		return task;
	}

	/** The clinician's name: the provider's person, else the provider's own name. */
	static String requesterName(Provider provider) {
		if (provider == null) {
			return null;
		}
		if (provider.getPerson() != null && provider.getPerson().getPersonName() != null) {
			String name = provider.getPerson().getPersonName().getFullName();
			if (StringUtils.isNotBlank(name)) {
				return name;
			}
		}
		return StringUtils.trimToNull(provider.getName());
	}

	private static void post(Bundle bundle, Resource resource, String fullUrl, String ifNoneExist) {
		bundle.addEntry().setFullUrl(fullUrl).setResource(resource).getRequest().setMethod(Bundle.HTTPVerb.POST)
		        .setUrl(resource.fhirType()).setIfNoneExist(ifNoneExist);
	}

	/** A stable urn:uuid for the order's Task (the order UUID itself is the MedicationRequest's). */
	static String taskUuid(DrugOrder order) {
		return java.util.UUID.nameUUIDFromBytes(("Task/" + order.getUuid()).getBytes(java.nio.charset.StandardCharsets.UTF_8))
		        .toString();
	}

	/** "1j=TDF-3TC-DTG" -> "1j" when the IG lists it; null otherwise. */
	static String regimenCode(String regimenName) {
		if (regimenName == null || regimenName.indexOf('=') < 1) {
			return null;
		}
		String code = regimenName.substring(0, regimenName.indexOf('=')).trim().toLowerCase(Locale.ENGLISH);
		return ART_REGIMENS.containsKey(code) ? code : null;
	}

	/** The drug order is the regimen: same drug combination ("4j=TDF-3TC-DTG (TLD)" and drug "TDF-3TC-DTG"). */
	static boolean sameRegimen(String regimenName, DrugOrder order) {
		Concept drug = order.getDrug() != null && order.getDrug().getConcept() != null ? order.getDrug().getConcept()
		        : order.getConcept();
		String drugName = PrescriptionBundleBuilder.conceptName(drug);
		return drugName != null && combination(regimenName.substring(regimenName.indexOf('=') + 1))
		        .equals(combination(drugName));
	}

	private static String combination(String name) {
		return name.replaceAll("\\(.*?\\)", "").toUpperCase(Locale.ENGLISH).replaceAll("[^A-Z0-9]", "");
	}

	/** Duration of the order in days, when its unit is days, weeks or months. */
	static Integer supplyDays(DrugOrder order) {
		if (order.getDuration() == null || order.getDurationUnits() == null) {
			return null;
		}
		String unit = StringUtils.defaultString(PrescriptionBundleBuilder.conceptName(order.getDurationUnits()))
		        .toLowerCase(Locale.ENGLISH);
		if (unit.startsWith("day")) {
			return order.getDuration();
		}
		if (unit.startsWith("week")) {
			return order.getDuration() * 7;
		}
		if (unit.startsWith("month")) {
			return order.getDuration() * 30;
		}
		log.debug("Drug order {}: duration unit '{}' not converted to days", order.getUuid(), unit);
		return null;
	}

	private static Optional<Obs> find(List<Obs> obs, String conceptUuid) {
		return obs.stream().filter(o -> o.getConcept() != null && conceptUuid.equals(o.getConcept().getUuid()))
		        .findFirst();
	}
}
