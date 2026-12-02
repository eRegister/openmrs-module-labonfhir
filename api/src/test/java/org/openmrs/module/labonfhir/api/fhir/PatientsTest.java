package org.openmrs.module.labonfhir.api.fhir;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;

import java.util.List;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;
import org.junit.Test;

public class PatientsTest {

	/** The test patient as the HIV follow-up bundle carries it (B2148000297/23, "test laboratory"). */
	private static Patient testPatient() {
		Patient patient = new Patient();
		patient.setId("e5f0fb7d-ae56-4d25-a57d-b2bf1a28ae5c");
		patient.addIdentifier().setUse(Identifier.IdentifierUse.OFFICIAL).setSystem(Patients.EREGISTER_ID_SYSTEM)
		        .setValue("B2148000297/23");
		patient.addName().setFamily("laboratory").addGiven("test");
		return patient;
	}

	@Test
	public void declaresTheBonoloPatientProfileOnce() {
		Patient patient = testPatient();

		assertThat(Patients.conform(patient), empty());
		Patients.conform(patient);

		List<String> profiles = patient.getMeta().getProfile().stream().map(CanonicalType::getValue)
		        .collect(Collectors.toList());
		assertThat(profiles, contains(Patients.PROFILE));
	}

	@Test
	public void keepsOneERegisterIdPreferringTheOfficialOne() {
		Patient patient = testPatient();
		patient.getIdentifier().add(0, new Identifier().setUse(Identifier.IdentifierUse.SECONDARY)
		        .setSystem(Patients.EREGISTER_ID_SYSTEM).setValue("OLD-1"));
		patient.addIdentifier().setSystem("http://fhir.health.gov.ls/sid/national-id").setValue("123");

		assertThat(Patients.conform(patient), empty());

		assertThat(patient.getIdentifier(), hasSize(2));
		assertThat(patient.getIdentifierFirstRep().getValue(), equalTo("B2148000297/23"));
	}

	@Test
	public void dropsWhatTheProfileForbidsAndIncompleteNames() {
		Patient patient = testPatient();
		patient.setMaritalStatus(new CodeableConcept().setText("Married"));
		patient.addPhoto().setUrl("http://example.org/photo");
		patient.addName().setFamily("laboratory"); // no given name

		Patients.conform(patient);

		assertThat(patient.hasMaritalStatus(), is(false));
		assertThat(patient.hasPhoto(), is(false));
		assertThat(patient.getName(), hasSize(1));
	}

	@Test
	public void reportsWhatItCannotFix() {
		Patient patient = new Patient();
		patient.addName().setFamily("laboratory");

		List<String> problems = Patients.conform(patient);

		assertThat(problems, hasSize(2));
		assertThat(patient.getMeta().hasProfile(Patients.PROFILE), is(true));
	}
}
