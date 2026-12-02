package org.openmrs.module.labonfhir.api.hivfollowup;

import static org.openmrs.module.labonfhir.api.prescription.BonoloConcepts.SYSTEM_CONCEPT;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.openmrs.Concept;
import org.openmrs.module.fhir2.api.translators.ConceptTranslator;
import org.openmrs.module.labonfhir.api.prescription.PrescriptionBundleBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Concept -> CodeableConcept. FHIR2's ConceptTranslator gives the concept UUID coding plus one coding per concept
 * mapping whose source has a URL in fhir_concept_source (LOINC, CIEL, LSMOH DISA on eRegister). The UUID coding has
 * no system there; it gets the eRegister concept system.
 */
@Component
public class ConceptCodings {

	@Autowired
	private ConceptTranslator conceptTranslator;

	public ConceptCodings() {
	}

	ConceptCodings(ConceptTranslator conceptTranslator) {
		this.conceptTranslator = conceptTranslator;
	}

	public CodeableConcept toCodeableConcept(Concept concept) {
		if (concept == null) {
			return null;
		}
		CodeableConcept codeableConcept = conceptTranslator.toFhirResource(concept);
		if (codeableConcept == null) {
			codeableConcept = new CodeableConcept();
		}
		addConceptSystem(codeableConcept);
		String name = PrescriptionBundleBuilder.conceptName(concept);
		boolean hasUuidCoding = codeableConcept.getCoding().stream()
		        .anyMatch(c -> SYSTEM_CONCEPT.equals(c.getSystem()) && concept.getUuid().equals(c.getCode()));
		if (!hasUuidCoding) {
			codeableConcept.getCoding().add(0, new Coding(SYSTEM_CONCEPT, concept.getUuid(), name));
		}
		if (!codeableConcept.hasText() && name != null) {
			codeableConcept.setText(name);
		}
		return codeableConcept;
	}

	/** Codings without a system are OpenMRS concept UUIDs (FHIR2 convention): give them the eRegister system. */
	public static void addConceptSystem(CodeableConcept codeableConcept) {
		if (codeableConcept == null) {
			return;
		}
		for (Coding coding : codeableConcept.getCoding()) {
			if (!coding.hasSystem() && coding.hasCode()) {
				coding.setSystem(SYSTEM_CONCEPT);
			}
		}
	}
}
