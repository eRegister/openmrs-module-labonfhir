package org.openmrs.module.labonfhir.api.hivfollowup;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.MethodOutcome;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.instance.model.api.IBaseOperationOutcome;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.openmrs.Encounter;
import org.openmrs.api.EncounterService;
import org.openmrs.module.labonfhir.api.model.FailedTask;
import org.openmrs.module.labonfhir.api.service.LabOnFhirService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Builds, validates and sends the HIV follow-up bundle of one encounter to the FHIR server at labonfhir.lisUrl, using
 * the Bonolo server's client (labOrderFhirClient: labonfhir.lisUrl, its auth and SSL settings).
 * <p>
 * Validation: Bundle/$validate on that server (base R4) before the POST. Its issues are logged; with errors the
 * bundle is not sent unless labonfhir.hivFollowUp.sendOnValidationError is true. Dry run (labonfhir.hivFollowUp.dryRun
 * or {@link #dryRun}): build and validate, write the bundle and the validation outcome to files, never POST.
 * <p>
 * A failed send is recorded as a FailedTask of type HIV_FOLLOW_UP keyed by encounter uuid, and RetryFailedTasks
 * rebuilds it from current data.
 */
@Component
public class HivFollowUpSender {

	private static final Logger log = LoggerFactory.getLogger(HivFollowUpSender.class);

	public enum Status {
		SKIPPED, DRY_RUN, SENT, INVALID, FAILED
	}

	/** What happened to one encounter. */
	public static final class Outcome {

		private final Status status;

		private final String message;

		private final Bundle bundle;

		private final OperationOutcome validation;

		private final File bundleFile;

		private final Bundle response;

		private final List<String> warnings;

		Outcome(Status status, String message, Bundle bundle, OperationOutcome validation, File bundleFile,
		    Bundle response, List<String> warnings) {
			this.status = status;
			this.message = message;
			this.bundle = bundle;
			this.validation = validation;
			this.bundleFile = bundleFile;
			this.response = response;
			this.warnings = warnings;
		}

		public Status getStatus() {
			return status;
		}

		public String getMessage() {
			return message;
		}

		public Bundle getBundle() {
			return bundle;
		}

		public OperationOutcome getValidation() {
			return validation;
		}

		public File getBundleFile() {
			return bundleFile;
		}

		public Bundle getResponse() {
			return response;
		}

		public List<String> getWarnings() {
			return warnings;
		}
	}

	@Autowired
	@Qualifier("labOrderFhirClient")
	private IGenericClient client;

	@Autowired
	@Qualifier("fhirR4")
	private FhirContext ctx;

	@Autowired
	private HivFollowUpConfig config;

	@Autowired
	private HivFollowUpBundleBuilder builder;

	@Autowired
	private LabOnFhirService labOnFhirService;

	@Autowired
	@Qualifier("encounterService")
	private EncounterService encounterService;

	/** True when bundles are really POSTed: the push is active and not in dry run. */
	public boolean isLive() {
		return config.isActive() && !config.isDryRun();
	}

	/** Called by the event listener: honours the activate and dry-run settings; failures are recorded for retry. */
	public void send(String encounterUuid) {
		if (!config.isActive()) {
			return;
		}
		Encounter encounter = encounterService.getEncounterByUuid(encounterUuid);
		if (encounter == null) {
			return;
		}
		try {
			Outcome outcome = config.isDryRun() ? dryRun(encounter) : sendOrThrow(encounter);
			if (outcome.getStatus() == Status.INVALID) {
				recordFailure(encounterUuid, outcome.getMessage());
			}
		}
		catch (Exception e) {
			log.error("Failed to send HIV follow-up bundle of encounter " + encounterUuid + ": "
			        + org.openmrs.module.labonfhir.api.fhir.Codings.describe(e), e);
			recordFailure(encounterUuid, e.getMessage());
		}
	}

	/** Builds, validates and writes the bundle to the dry-run directory. Never POSTs. */
	public Outcome dryRun(Encounter encounter) throws IOException {
		HivFollowUpBundleBuilder.Result result = builder.build(encounter);
		if (!result.hasBundle()) {
			return skipped(encounter, result);
		}
		OperationOutcome validation = config.isValidate() ? validate(encounter.getUuid(), result.getBundle()) : null;
		File file = write(encounter.getUuid(), result.getBundle(), validation);
		log.info("Dry run: HIV follow-up bundle of encounter {} written to {} ({} entries, {} validation errors)",
		    new Object[] { encounter.getUuid(), file, result.getBundle().getEntry().size(), errors(validation).size() });
		return new Outcome(Status.DRY_RUN, "written to " + file, result.getBundle(), validation, file, null,
		        result.getWarnings());
	}

	/** Builds, validates and POSTs the bundle. Throws if the server refuses it. */
	public Outcome sendOrThrow(Encounter encounter) {
		HivFollowUpBundleBuilder.Result result = builder.build(encounter);
		if (!result.hasBundle()) {
			return skipped(encounter, result);
		}
		OperationOutcome validation = null;
		if (config.isValidate()) {
			validation = validate(encounter.getUuid(), result.getBundle());
			List<String> errors = errors(validation);
			if (!errors.isEmpty() && !config.isSendOnValidationError()) {
				String message = "not sent, " + errors.size() + " validation error(s): " + String.join("; ", errors);
				log.error("HIV follow-up bundle of encounter {} {}", encounter.getUuid(), message);
				return new Outcome(Status.INVALID, message, result.getBundle(), validation, null, null,
				        result.getWarnings());
			}
		}
		Bundle response = client.transaction().withBundle(result.getBundle()).execute();
		log.info("Sent HIV follow-up bundle of encounter {}: {}", encounter.getUuid(), summary(response));
		if (log.isDebugEnabled()) {
			log.debug(ctx.newJsonParser().setPrettyPrint(true).encodeResourceToString(result.getBundle()));
		}
		return new Outcome(Status.SENT, summary(response), result.getBundle(), validation, null, response,
		        result.getWarnings());
	}

	/** Bundle/$validate on the FHIR server. Validation problems are returned, not thrown. */
	OperationOutcome validate(String encounterUuid, Bundle bundle) {
		OperationOutcome outcome;
		try {
			MethodOutcome result = client.validate().resource(bundle).execute();
			IBaseOperationOutcome oo = result.getOperationOutcome();
			outcome = oo instanceof OperationOutcome ? (OperationOutcome) oo : new OperationOutcome();
		}
		catch (BaseServerResponseException e) {
			// HAPI answers 412 (or 422) with the OperationOutcome when the resource is invalid
			if (e.getOperationOutcome() instanceof OperationOutcome) {
				outcome = (OperationOutcome) e.getOperationOutcome();
			} else {
				outcome = new OperationOutcome();
				outcome.addIssue().setSeverity(OperationOutcome.IssueSeverity.ERROR)
				        .setCode(OperationOutcome.IssueType.EXCEPTION)
				        .setDiagnostics("$validate failed: HTTP " + e.getStatusCode() + " " + e.getMessage());
			}
		}
		for (OperationOutcome.OperationOutcomeIssueComponent issue : outcome.getIssue()) {
			String line = describe(issue);
			switch (issue.getSeverity() == null ? OperationOutcome.IssueSeverity.INFORMATION : issue.getSeverity()) {
				case FATAL:
				case ERROR:
					log.error("Validation of HIV follow-up bundle of encounter {}: {}", encounterUuid, line);
					break;
				case WARNING:
					log.warn("Validation of HIV follow-up bundle of encounter {}: {}", encounterUuid, line);
					break;
				default:
					log.debug("Validation of HIV follow-up bundle of encounter {}: {}", encounterUuid, line);
			}
		}
		return outcome;
	}

	static List<String> errors(OperationOutcome outcome) {
		if (outcome == null) {
			return new ArrayList<>();
		}
		return outcome.getIssue().stream()
		        .filter(i -> i.getSeverity() == OperationOutcome.IssueSeverity.ERROR
		                || i.getSeverity() == OperationOutcome.IssueSeverity.FATAL)
		        .map(HivFollowUpSender::describe).collect(Collectors.toList());
	}

	static String describe(OperationOutcome.OperationOutcomeIssueComponent issue) {
		String where = issue.getExpression().isEmpty() ? issue.getLocation().stream().map(Object::toString)
		        .collect(Collectors.joining(",")) : issue.getExpression().get(0).getValue();
		return (issue.getSeverity() == null ? "" : issue.getSeverity().toCode()) + " " + StringUtils.trimToEmpty(where)
		        + ": " + StringUtils.trimToEmpty(issue.getDiagnostics());
	}

	private File write(String encounterUuid, Bundle bundle, OperationOutcome validation) throws IOException {
		File dir = config.getDryRunDirectory();
		if (!dir.isDirectory() && !dir.mkdirs()) {
			throw new IOException("Cannot create dry-run directory " + dir);
		}
		String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
		String name = "hiv-follow-up-" + encounterUuid + "-" + stamp;
		File file = new File(dir, name + ".json");
		Files.write(file.toPath(),
		    ctx.newJsonParser().setPrettyPrint(true).setSuppressNarratives(true).encodeResourceToString(bundle).getBytes(StandardCharsets.UTF_8));
		if (validation != null) {
			Files.write(new File(dir, name + ".validation.json").toPath(), ctx.newJsonParser().setPrettyPrint(true)
			        .encodeResourceToString(validation).getBytes(StandardCharsets.UTF_8));
		}
		return file;
	}

	private Outcome skipped(Encounter encounter, HivFollowUpBundleBuilder.Result result) {
		log.info("HIV follow-up bundle of encounter {} not sent: {}", encounter.getUuid(), result.getSkipReason());
		return new Outcome(Status.SKIPPED, result.getSkipReason(), null, null, null, null, result.getWarnings());
	}

	/** e.g. "Observation: 201 Created x5, 200 OK x2; Patient: 200 OK x1". */
	static String summary(Bundle response) {
		if (response == null) {
			return "no response bundle";
		}
		java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
		for (Bundle.BundleEntryComponent entry : response.getEntry()) {
			String location = entry.getResponse().getLocation();
			String type = location == null ? "?" : location.split("/")[0];
			String key = type + " " + entry.getResponse().getStatus();
			counts.merge(key, 1, Integer::sum);
		}
		return counts.entrySet().stream().map(e -> e.getKey() + " x" + e.getValue()).collect(Collectors.joining(", "));
	}

	private void recordFailure(String encounterUuid, String error) {
		FailedTask failed = new FailedTask();
		failed.setTaskType(FailedTask.TYPE_HIV_FOLLOW_UP);
		failed.setTaskUuid(encounterUuid);
		failed.setError(StringUtils.abbreviate(String.valueOf(error), 255));
		failed.setIsSent(false);
		labOnFhirService.saveOrUpdateFailedTask(failed);
	}
}
