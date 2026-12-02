package org.openmrs.module.labonfhir.api.fhir;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Task;
import org.junit.Test;

public class BundleEntriesTest {

	@Test
	public void addPut_shouldSetFullUrlOnTheServerBaseAndPutById() {
		Task task = new Task();
		task.setId("185a59c5-8409-4251-b4e0-72b1d48aaf80");
		Bundle bundle = new Bundle();

		Bundle.BundleEntryComponent entry = BundleEntries.addPut(bundle, task, "https://cloud.bonolohealth.gov.ls/fhir/");

		assertThat(entry.getFullUrl(),
		    equalTo("https://cloud.bonolohealth.gov.ls/fhir/Task/185a59c5-8409-4251-b4e0-72b1d48aaf80"));
		assertThat(entry.getRequest().getMethod(), equalTo(Bundle.HTTPVerb.PUT));
		assertThat(entry.getRequest().getUrl(), equalTo("Task/185a59c5-8409-4251-b4e0-72b1d48aaf80"));
	}

	@Test
	public void fullUrl_withoutServerBaseFallsBackToUrnUuidForUuidIds() {
		Patient uuid = new Patient();
		uuid.setId("84489B85-e2c9-4ae0-9ff7-1d63f4f2dfce");
		assertThat(BundleEntries.fullUrl(" ", uuid), equalTo("urn:uuid:84489b85-e2c9-4ae0-9ff7-1d63f4f2dfce"));

		Patient other = new Patient();
		other.setId("not-a-uuid");
		assertThat(BundleEntries.fullUrl(null, other), nullValue());
	}
}
