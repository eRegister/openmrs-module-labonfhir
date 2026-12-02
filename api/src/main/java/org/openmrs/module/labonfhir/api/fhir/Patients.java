package org.openmrs.module.labonfhir.api.fhir;

import java.util.ArrayList;
import java.util.List;

import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;

/**
 * Makes a Patient declare and meet the Bonolo CDU IG's bonolo-patient profile, which the HAPI FHIR server at
 * labonfhir.lisUrl requires of every Patient written to it (HAPI-0575):
 * <ul>
 * <li>meta.profile names bonolo-patient;</li>
 * <li>exactly one eregister-id identifier (the first one is kept, preferring use = official);</li>
 * <li>only names with both a family and a given name;</li>
 * <li>no maritalStatus and no photo (max 0 in the profile).</li>
 * </ul>
 * Run it after the identifiers have their IG systems (PrescriptionBundleBuilder.filterPatient).
 */
public final class Patients {

	public static final String PROFILE = "http://fhir.health.gov.ls/bonolo-cdu/StructureDefinition/bonolo-patient";

	public static final String EREGISTER_ID_SYSTEM = "http://fhir.health.gov.ls/sid/eregister-id";

	private Patients() {
	}

	/**
	 * @return what still keeps the Patient from meeting the profile (empty when it does); the server will refuse it
	 */
	public static List<String> conform(Patient patient) {
		List<String> problems = new ArrayList<>();
		if (!patient.getMeta().hasProfile(PROFILE)) {
			patient.getMeta().addProfile(PROFILE);
		}
		patient.setMaritalStatus(null);
		patient.setPhoto(null);

		Identifier eRegister = null;
		for (Identifier identifier : patient.getIdentifier()) {
			if (EREGISTER_ID_SYSTEM.equals(identifier.getSystem()) && identifier.hasValue()
			        && (eRegister == null || (identifier.getUse() == Identifier.IdentifierUse.OFFICIAL
			                && eRegister.getUse() != Identifier.IdentifierUse.OFFICIAL))) {
				eRegister = identifier;
			}
		}
		List<Identifier> identifiers = new ArrayList<>();
		for (Identifier identifier : patient.getIdentifier()) {
			if (!EREGISTER_ID_SYSTEM.equals(identifier.getSystem()) || identifier == eRegister) {
				identifiers.add(identifier);
			}
		}
		patient.setIdentifier(identifiers);
		if (eRegister == null) {
			problems.add("no " + EREGISTER_ID_SYSTEM + " identifier");
		}

		List<HumanName> names = new ArrayList<>();
		for (HumanName name : patient.getName()) {
			if (name.hasFamily() && name.hasGiven()) {
				names.add(name);
			}
		}
		patient.setName(names);
		if (names.isEmpty()) {
			problems.add("no name with both a family and a given name");
		}
		return problems;
	}
}
