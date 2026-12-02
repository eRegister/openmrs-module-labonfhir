package org.openmrs.module.labonfhir.api.hivfollowup;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.mockito.Matchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;

import ca.uhn.fhir.rest.api.MethodOutcome;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ITransaction;
import ca.uhn.fhir.rest.gclient.ITransactionTyped;
import ca.uhn.fhir.rest.gclient.IValidate;
import ca.uhn.fhir.rest.gclient.IValidateUntyped;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.openmrs.Encounter;
import org.openmrs.module.labonfhir.api.service.LabOnFhirService;

public class HivFollowUpSenderTest {

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private HivFollowUpSender sender;

	private IGenericClient client;

	private IValidateUntyped validate;

	private ITransactionTyped<Bundle> transaction;

	private HivFollowUpConfig config;

	private Encounter encounter;

	@Before
	@SuppressWarnings("unchecked")
	public void setUp() throws Exception {
		HivFollowUpBundleBuilderTest.HivFollowUpBuilderHarness harness = new HivFollowUpBundleBuilderTest.HivFollowUpBuilderHarness();
		config = harness.config;
		when(config.isValidate()).thenReturn(true);
		when(config.getDryRunDirectory()).thenReturn(folder.getRoot());

		client = mock(IGenericClient.class);
		IValidate validateStart = mock(IValidate.class);
		validate = mock(IValidateUntyped.class);
		when(client.validate()).thenReturn(validateStart);
		when(validateStart.resource(any(org.hl7.fhir.instance.model.api.IBaseResource.class))).thenReturn(validate);
		ITransaction transactionStart = mock(ITransaction.class);
		transaction = mock(ITransactionTyped.class);
		when(client.transaction()).thenReturn(transactionStart);
		when(transactionStart.withBundle(any(Bundle.class))).thenReturn(transaction);
		Bundle response = new Bundle();
		response.addEntry().getResponse().setStatus("201 Created").setLocation("Observation/x/_history/1");
		when(transaction.execute()).thenReturn(response);

		sender = new HivFollowUpSender();
		set("client", client);
		set("ctx", Fixtures.FHIR);
		set("config", config);
		set("builder", harness.builder);
		set("labOnFhirService", mock(LabOnFhirService.class));

		encounter = Fixtures.encounter("encounter-9b150200.json");
	}

	private void set(String name, Object value) throws Exception {
		Field field = HivFollowUpSender.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(sender, value);
	}

	private static MethodOutcome outcome(OperationOutcome.IssueSeverity severity, String message) {
		OperationOutcome oo = new OperationOutcome();
		oo.addIssue().setSeverity(severity).setDiagnostics(message).addExpression("Bundle.entry[0]");
		return new MethodOutcome().setOperationOutcome(oo);
	}

	@Test
	public void dryRunValidatesAndWritesTheBundleButNeverPosts() throws Exception {
		when(validate.execute()).thenReturn(outcome(OperationOutcome.IssueSeverity.INFORMATION, "All OK"));

		HivFollowUpSender.Outcome outcome = sender.dryRun(encounter);

		assertThat(outcome.getStatus(), equalTo(HivFollowUpSender.Status.DRY_RUN));
		File file = outcome.getBundleFile();
		assertThat(file.isFile(), is(true));
		assertThat(new String(Files.readAllBytes(file.toPath()), "UTF-8"), containsString("\"type\": \"transaction\""));
		assertThat(new File(file.getPath().replace(".json", ".validation.json")).isFile(), is(true));
		verify(client, never()).transaction();
	}

	@Test
	public void validationErrorsStopTheSend() {
		when(validate.execute()).thenReturn(outcome(OperationOutcome.IssueSeverity.ERROR, "bad reference"));

		HivFollowUpSender.Outcome outcome = sender.sendOrThrow(encounter);

		assertThat(outcome.getStatus(), equalTo(HivFollowUpSender.Status.INVALID));
		assertThat(outcome.getMessage(), containsString("error Bundle.entry[0]: bad reference"));
		verify(client, never()).transaction();
	}

	@Test
	public void validationErrorReturnedAs412IsReadToo() {
		OperationOutcome oo = new OperationOutcome();
		oo.addIssue().setSeverity(OperationOutcome.IssueSeverity.ERROR).setDiagnostics("invalid");
		PreconditionFailedException failed = new PreconditionFailedException("invalid", oo);
		when(validate.execute()).thenThrow(failed);

		assertThat(sender.sendOrThrow(encounter).getStatus(), equalTo(HivFollowUpSender.Status.INVALID));
	}

	@Test
	public void validBundleIsPosted() {
		when(validate.execute()).thenReturn(outcome(OperationOutcome.IssueSeverity.WARNING, "best practice"));

		HivFollowUpSender.Outcome outcome = sender.sendOrThrow(encounter);

		assertThat(outcome.getStatus(), equalTo(HivFollowUpSender.Status.SENT));
		assertThat(outcome.getMessage(), equalTo("Observation 201 Created x1"));
		verify(transaction).execute();
	}

	@Test
	public void sendOnValidationErrorOverrides() {
		when(config.isSendOnValidationError()).thenReturn(true);
		when(validate.execute()).thenReturn(outcome(OperationOutcome.IssueSeverity.ERROR, "bad"));

		assertThat(sender.sendOrThrow(encounter).getStatus(), equalTo(HivFollowUpSender.Status.SENT));
	}
}
