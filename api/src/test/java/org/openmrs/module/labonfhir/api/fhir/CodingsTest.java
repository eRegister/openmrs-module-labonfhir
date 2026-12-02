package org.openmrs.module.labonfhir.api.fhir;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;

import java.util.Collections;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.Specimen;
import org.junit.Test;
import org.openmrs.module.labonfhir.api.prescription.BonoloConcepts;

public class CodingsTest {

	private static final FhirContext CTX = FhirContext.forR4();

	@Test
	public void conceptUuidCodingsGetTheEregisterConceptSystem() {
		// as FHIR2 serves the Viral Load ServiceRequest on eRegister
		ServiceRequest request = new ServiceRequest();
		request.getCode().addCoding(new Coding(null, "92d73e24-122e-4f3e-8447-fb972f01b617", "HIVTC, Lab Test, Viral Load"));
		request.getCode().addCoding(new Coding("http://loinc.org", "20447-9", null));
		Specimen specimen = new Specimen();
		specimen.setId("spec");
		specimen.getType().addCoding(new Coding(null, "23c1ac3f-9aa9-4261-b434-622dab8fe2bd", "Blood"));
		request.addContained(specimen);

		Codings.addMissingSystems(CTX, request);

		assertThat(request.getCode().getCoding().get(0).getSystem(), equalTo(BonoloConcepts.SYSTEM_CONCEPT));
		assertThat(request.getCode().getCoding().get(1).getSystem(), equalTo("http://loinc.org"));
		assertThat(((Specimen) request.getContained().get(0)).getType().getCodingFirstRep().getSystem(),
		    equalTo(BonoloConcepts.SYSTEM_CONCEPT));
	}

	@Test
	public void identifierTypeCodingsWithoutSystemAreDroppedKeepingTheText() {
		Patient patient = new Patient();
		patient.addIdentifier().setValue("B2148000313/23").setType(
		    new CodeableConcept().setCoding(Collections.unmodifiableList(Collections.singletonList(
		        new Coding(null, "81433852-3f10-11e4-adec-0800271c1b75", null)))).setText("Patient Identifier"));
		patient.addIdentifier().setValue("X").setType(
		    new CodeableConcept().addCoding(new Coding(null, "0d2ac572-8de3-46c8-9976-1f78899c599f", null)));

		Codings.addMissingSystems(CTX, patient);

		assertThat(patient.getIdentifier().get(0).getType().hasCoding(), is(false));
		assertThat(patient.getIdentifier().get(0).getType().getText(), equalTo("Patient Identifier"));
		assertThat(patient.getIdentifier().get(1).hasType(), is(false));
		assertThat(patient.getIdentifier().get(1).getValue(), equalTo("X"));
	}

	@Test
	public void describeListsEveryIssueOfTheServersOutcome() {
		OperationOutcome outcome = new OperationOutcome();
		outcome.addIssue().setSeverity(OperationOutcome.IssueSeverity.ERROR).setDiagnostics("Coding has no system")
		        .addExpression("Bundle.entry[0].resource.identifier[0].type");
		outcome.addIssue().setSeverity(OperationOutcome.IssueSeverity.ERROR).setDiagnostics("Second problem");

		String text = Codings.describe(new UnprocessableEntityException("HTTP 422", outcome));

		assertThat(text, containsString("error Bundle.entry[0].resource.identifier[0].type: Coding has no system"));
		assertThat(text, containsString("Second problem"));
	}
}
