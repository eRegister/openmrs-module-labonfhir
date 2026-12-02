package org.openmrs.module.labonfhir.api.hivfollowup;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.openmrs.Concept;
import org.openmrs.api.AdministrationService;
import org.openmrs.api.ConceptService;
import org.openmrs.module.labonfhir.LabOnFhirConfig;
import org.openmrs.util.OpenmrsUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Settings of the "HIV Treatment and Care Follow Up 2026" push, all read from global properties (see config.xml).
 * The Bonolo Health fields are concept UUIDs, resolved once in the dictionary at module start ({@link #problems()}):
 * they are never looked up by name at run time.
 */
@Component
public class HivFollowUpConfig {

	public static final String GP_ACTIVATE = "labonfhir.hivFollowUp.activate";

	public static final String GP_FORM_NAME = "labonfhir.hivFollowUp.formName";

	public static final String GP_BONOLO_GROUP = "labonfhir.hivFollowUp.bonoloGroupConcept";

	public static final String GP_BONOLO_FIELDS = "labonfhir.hivFollowUp.bonoloFields";

	public static final String GP_FORM_FIELDS = "labonfhir.hivFollowUp.formFields";

	public static final String GP_OBSERVATION_CATEGORY = "labonfhir.hivFollowUp.observationCategory";

	public static final String GP_IDENTIFIER_SYSTEM_BASE = "labonfhir.identifierSystemBase";

	public static final String GP_DRY_RUN = "labonfhir.hivFollowUp.dryRun";

	public static final String GP_DRY_RUN_DIRECTORY = "labonfhir.hivFollowUp.dryRunDirectory";

	public static final String GP_VALIDATE = "labonfhir.hivFollowUp.validate";

	public static final String GP_SEND_ON_VALIDATION_ERROR = "labonfhir.hivFollowUp.sendOnValidationError";

	public static final String GP_INCLUDE_ORDERS = "labonfhir.hivFollowUp.includeOrders";

	public static final String DEFAULT_FORM_NAME = "HIV Treatment and Care Follow Up 2026";

	/** "Bonolo Health" obs group of the form. */
	public static final String DEFAULT_BONOLO_GROUP = "887d6e74-5bda-4dbc-b011-8debcf16abcf";

	/**
	 * Type of Visit, Pick-up Locker Type, Pick-up District, E-locker Pickup Location Maseru / Mafeteng / Mohales Hoek,
	 * Retail Pharmacy Pickup location Mohales Hoek / Mafeteng, MDR-TB, Any known drug allergies (labelled "Any known
	 * drug allergies" in the form), If yes, please specify (the allergy details). The pickup locations were resolved by name in the eRegister dictionary on
	 * 2026-11-24 (it spells "Mohales Hoek" without an apostrophe).
	 */
	public static final String DEFAULT_BONOLO_FIELDS = "b852cc59-30d0-4ac4-b793-778cb36f2922,"
	        + "c128a7a7-45e9-4313-a49a-75b67b060456," + "79186178-1fed-4645-9d12-bfac0956ac56,"
	        + "cfee8964-e9b0-4a09-8ad7-fb48bd643a46," + "f1e0d69f-130e-41c3-8523-478ed5d889bb,"
	        + "2c3e0e68-4756-48a8-9fb4-6c1a61fd2f1a," + "87377aaa-f52a-45fb-90c5-2c3788cc440a,"
	        + "96d64908-3423-4c3b-b8a1-c57fac8968bd," + "0ddc8607-586a-4beb-bd78-c22f45a08054," + "9e29ee3b-c125-457e-b333-0461db54079a";

	/** Questions of the form outside the Bonolo Health section, sent as standalone Observations: Return visit date. */
	public static final String DEFAULT_FORM_FIELDS = "88489023-783b-4021-b7a9-05ca9877bf67";

	public static final String DEFAULT_OBSERVATION_CATEGORY = "http://terminology.hl7.org/CodeSystem/observation-category|social-history";

	/** The identifier namespace of the Bonolo Health CDU FHIR IG (http://fhir.health.gov.ls/sid/). */
	public static final String DEFAULT_IDENTIFIER_SYSTEM_BASE = "http://fhir.health.gov.ls/sid/";

	public static final String OBSERVATION_CATEGORY_SYSTEM = "http://terminology.hl7.org/CodeSystem/observation-category";

	@Autowired
	@Qualifier("adminService")
	private AdministrationService administrationService;

	@Autowired
	private ConceptService conceptService;

	@Autowired
	private LabOnFhirConfig labOnFhirConfig;

	/** Sent only when this and labonfhir.activateFhirPush are both true. */
	public boolean isActive() {
		return Boolean.parseBoolean(gp(GP_ACTIVATE, "false")) && Boolean.TRUE.equals(labOnFhirConfig.getActivateFhirPush());
	}

	/** Dry run: the bundle is built, validated and written to {@link #getDryRunDirectory()}, never POSTed. */
	public boolean isDryRun() {
		return Boolean.parseBoolean(gp(GP_DRY_RUN, "false"));
	}

	public boolean isValidate() {
		return Boolean.parseBoolean(gp(GP_VALIDATE, "true"));
	}

	/**
	 * Also send the encounter's lab orders (ServiceRequest) and drug orders (MedicationRequest). Off by default:
	 * prescriptions reach Bonolo through INT-01 (CduPublicationBuilder), and a MedicationRequest without the
	 * bonolo-medication-request profile makes the server refuse the whole bundle.
	 */
	public boolean isIncludeOrders() {
		return Boolean.parseBoolean(gp(GP_INCLUDE_ORDERS, "false"));
	}

	public boolean isSendOnValidationError() {
		return Boolean.parseBoolean(gp(GP_SEND_ON_VALIDATION_ERROR, "false"));
	}

	public File getDryRunDirectory() {
		String dir = gp(GP_DRY_RUN_DIRECTORY, "");
		if (StringUtils.isBlank(dir)) {
			return new File(OpenmrsUtil.getApplicationDataDirectory(), "labonfhir" + File.separator + "dry-run");
		}
		return new File(dir.trim());
	}

	public String getFormName() {
		return gp(GP_FORM_NAME, DEFAULT_FORM_NAME).trim();
	}

	public String getBonoloGroupConceptUuid() {
		return gp(GP_BONOLO_GROUP, DEFAULT_BONOLO_GROUP).trim();
	}

	/** Concept UUIDs of the Bonolo Health members to send, in the configured order. */
	public List<String> getBonoloFieldUuids() {
		return splitList(gp(GP_BONOLO_FIELDS, DEFAULT_BONOLO_FIELDS));
	}

	/**
	 * Concept UUIDs of other questions of the form (outside the Bonolo Health section) to send, each as a standalone
	 * Observation. Empty sends none.
	 */
	public List<String> getFormFieldUuids() {
		return splitList(gp(GP_FORM_FIELDS, DEFAULT_FORM_FIELDS));
	}

	/** "system|code" or just "code" (then the HL7 observation-category system). */
	public CodeableConcept getObservationCategory() {
		return parseCategory(gp(GP_OBSERVATION_CATEGORY, DEFAULT_OBSERVATION_CATEGORY));
	}

	public IdentifierSystems getIdentifierSystems() {
		return new IdentifierSystems(gp(GP_IDENTIFIER_SYSTEM_BASE, DEFAULT_IDENTIFIER_SYSTEM_BASE));
	}

	/** Concept UUIDs of lab tests sent with the bundle: the lab push's labonfhir.orderTestUuids. */
	public List<String> getLabTestConceptUuids() {
		return splitList(labOnFhirConfig.getOrderTestUuids());
	}

	/**
	 * Checks that every configured concept exists and is not retired. An empty list means the configuration is
	 * usable. Called at module start; the push is not switched on while this reports a problem.
	 */
	public List<String> problems() {
		List<String> problems = new ArrayList<>();
		if (StringUtils.isBlank(getFormName())) {
			problems.add(GP_FORM_NAME + " is empty");
		}
		checkConcept(problems, GP_BONOLO_GROUP, getBonoloGroupConceptUuid());
		List<String> fields = getBonoloFieldUuids();
		if (fields.isEmpty()) {
			problems.add(GP_BONOLO_FIELDS + " lists no concepts");
		}
		for (String uuid : fields) {
			checkConcept(problems, GP_BONOLO_FIELDS, uuid);
		}
		for (String uuid : getFormFieldUuids()) {
			checkConcept(problems, GP_FORM_FIELDS, uuid);
		}
		return problems;
	}

	private void checkConcept(List<String> problems, String property, String uuid) {
		Concept concept = conceptService.getConceptByUuid(uuid);
		if (concept == null) {
			problems.add(property + ": no concept with uuid " + uuid);
		} else if (concept.getRetired()) {
			problems.add(property + ": concept " + uuid + " is retired");
		}
	}

	static List<String> splitList(String value) {
		if (StringUtils.isBlank(value)) {
			return Collections.emptyList();
		}
		return Arrays.stream(value.split(",")).map(String::trim).filter(StringUtils::isNotEmpty).distinct()
		        .collect(Collectors.toList());
	}

	static CodeableConcept parseCategory(String value) {
		String v = StringUtils.trimToEmpty(value);
		CodeableConcept category = new CodeableConcept();
		int bar = v.lastIndexOf('|');
		if (bar >= 0) {
			category.addCoding().setSystem(v.substring(0, bar).trim()).setCode(v.substring(bar + 1).trim());
		} else {
			category.addCoding().setSystem(OBSERVATION_CATEGORY_SYSTEM).setCode(v);
		}
		return category;
	}

	private String gp(String property, String defaultValue) {
		String value = administrationService.getGlobalProperty(property);
		return StringUtils.isBlank(value) ? defaultValue : value;
	}
}
