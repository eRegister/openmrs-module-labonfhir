package org.openmrs.module.labonfhir.web.controller;

import java.util.List;

import ca.uhn.fhir.context.FhirContext;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Resource;
import org.openmrs.Encounter;
import org.openmrs.api.EncounterService;
import org.openmrs.api.context.Context;
import org.openmrs.module.labonfhir.api.fhir.Codings;
import org.openmrs.module.labonfhir.api.hivfollowup.HivFollowUpBundleBuilder;
import org.openmrs.module.labonfhir.api.hivfollowup.HivFollowUpConfig;
import org.openmrs.module.labonfhir.api.hivfollowup.HivFollowUpSender;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.openmrs.module.webservices.rest.web.v1_0.controller.BaseRestController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * The HIV Treatment and Care Follow Up bundle of one encounter. These work whether or not the push is switched on.
 * <ul>
 * <li>GET .../labonfhir/hivfollowup/preview?encounter=&lt;uuid&gt;: the Bundle that would be sent. Reads only.</li>
 * <li>POST .../labonfhir/hivfollowup/dryrun?encounter=&lt;uuid&gt;: builds, validates with Bundle/$validate on
 * labonfhir.lisUrl (if labonfhir.hivFollowUp.validate), writes the bundle and the outcome to the dry-run directory.
 * Never POSTs the bundle. Returns an OperationOutcome naming the file and listing validation issues.</li>
 * <li>POST .../labonfhir/hivfollowup/send?encounter=&lt;uuid&gt;: builds, validates and POSTs it now. Returns the
 * server's transaction-response Bundle, or an OperationOutcome if it was not sent.</li>
 * </ul>
 */
@Controller("labonfhir.hivFollowUpController")
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/labonfhir/hivfollowup")
public class HivFollowUpController extends BaseRestController {

	private static final Logger log = LoggerFactory.getLogger(HivFollowUpController.class);

	private static final MediaType JSON = MediaType.valueOf("application/json;charset=UTF-8");

	@Autowired
	private HivFollowUpBundleBuilder builder;

	@Autowired
	private HivFollowUpSender sender;

	@Autowired
	private HivFollowUpConfig config;

	@Autowired
	@Qualifier("fhirR4")
	private FhirContext fhirContext;

	@Autowired
	@Qualifier("encounterService")
	private EncounterService encounterService;

	@RequestMapping(value = "/preview", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<String> preview(@RequestParam("encounter") String encounterUuid) {
		requireReadPrivileges();
		Encounter encounter = encounterService.getEncounterByUuid(StringUtils.trimToEmpty(encounterUuid));
		if (encounter == null) {
			return outcome(HttpStatus.NOT_FOUND, "No encounter with uuid " + encounterUuid);
		}
		ResponseEntity<String> misconfigured = misconfigured();
		if (misconfigured != null) {
			return misconfigured;
		}
		HivFollowUpBundleBuilder.Result result = builder.build(encounter);
		if (!result.hasBundle()) {
			return outcome(HttpStatus.OK, "Encounter " + encounter.getUuid() + " would not be sent: " + result.getSkipReason());
		}
		return fhir(HttpStatus.OK, result.getBundle());
	}

	@RequestMapping(value = "/dryrun", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<String> dryRun(@RequestParam("encounter") String encounterUuid) throws Exception {
		requireReadPrivileges();
		Encounter encounter = encounterService.getEncounterByUuid(StringUtils.trimToEmpty(encounterUuid));
		if (encounter == null) {
			return outcome(HttpStatus.NOT_FOUND, "No encounter with uuid " + encounterUuid);
		}
		ResponseEntity<String> misconfigured = misconfigured();
		if (misconfigured != null) {
			return misconfigured;
		}
		return report(sender.dryRun(encounter));
	}

	@RequestMapping(value = "/send", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<String> send(@RequestParam("encounter") String encounterUuid) {
		requireReadPrivileges();
		Context.requirePrivilege("Manage Global Properties"); // sends patient data to the FHIR server
		Encounter encounter = encounterService.getEncounterByUuid(StringUtils.trimToEmpty(encounterUuid));
		if (encounter == null) {
			return outcome(HttpStatus.NOT_FOUND, "No encounter with uuid " + encounterUuid);
		}
		ResponseEntity<String> misconfigured = misconfigured();
		if (misconfigured != null) {
			return misconfigured;
		}
		try {
			HivFollowUpSender.Outcome outcome = sender.sendOrThrow(encounter);
			if (outcome.getStatus() == HivFollowUpSender.Status.SENT) {
				return fhir(HttpStatus.OK, outcome.getResponse());
			}
			return report(outcome);
		}
		catch (Exception e) {
			String reason = Codings.describe(e);
			log.error("HIV follow-up bundle of encounter " + encounter.getUuid() + " was not sent: " + reason, e);
			// not 502: the Bahmni proxy replaces a 502 body with its own error page, hiding the reason
			return outcome(HttpStatus.UNPROCESSABLE_ENTITY, "FHIR server refused the bundle: " + reason);
		}
	}

	private static void requireReadPrivileges() {
		Context.requirePrivilege("Get Encounters");
		Context.requirePrivilege("Get Patients");
		Context.requirePrivilege("Get Orders");
		Context.requirePrivilege("Get Observations");
	}

	private ResponseEntity<String> misconfigured() {
		List<String> problems = config.problems();
		return problems.isEmpty() ? null
		        : outcome(HttpStatus.INTERNAL_SERVER_ERROR, "HIV follow-up configuration problems: " + problems);
	}

	/** Outcome of a dry run or an unsent bundle: status, file, builder warnings, then the validation issues. */
	private ResponseEntity<String> report(HivFollowUpSender.Outcome result) {
		OperationOutcome outcome = new OperationOutcome();
		info(outcome, result.getStatus() + ": " + result.getMessage());
		if (result.getBundle() != null) {
			info(outcome, "entries: " + result.getBundle().getEntry().size());
		}
		for (String warning : result.getWarnings()) {
			outcome.addIssue().setSeverity(OperationOutcome.IssueSeverity.WARNING)
			        .setCode(OperationOutcome.IssueType.INFORMATIONAL).setDiagnostics("builder: " + warning);
		}
		if (result.getValidation() != null) {
			if (result.getValidation().getIssue().isEmpty()) {
				info(outcome, "$validate: no issues");
			}
			for (OperationOutcome.OperationOutcomeIssueComponent issue : result.getValidation().getIssue()) {
				outcome.addIssue(issue.copy());
			}
		} else {
			info(outcome, "$validate: not run (labonfhir.hivFollowUp.validate is false)");
		}
		return fhir(HttpStatus.OK, outcome);
	}

	private static void info(OperationOutcome outcome, String message) {
		outcome.addIssue().setSeverity(OperationOutcome.IssueSeverity.INFORMATION)
		        .setCode(OperationOutcome.IssueType.INFORMATIONAL).setDiagnostics(message);
	}

	private ResponseEntity<String> outcome(HttpStatus status, String message) {
		OperationOutcome outcome = new OperationOutcome();
		outcome.addIssue()
		        .setSeverity(status.is2xxSuccessful() ? OperationOutcome.IssueSeverity.INFORMATION
		                : OperationOutcome.IssueSeverity.ERROR)
		        .setCode(status.is2xxSuccessful() ? OperationOutcome.IssueType.INFORMATIONAL
		                : status == HttpStatus.NOT_FOUND ? OperationOutcome.IssueType.NOTFOUND
		                        : OperationOutcome.IssueType.EXCEPTION)
		        .setDiagnostics(message);
		return fhir(status, outcome);
	}

	private ResponseEntity<String> fhir(HttpStatus status, Resource resource) {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(JSON);
		return new ResponseEntity<String>(
		        fhirContext.newJsonParser().setPrettyPrint(true).setSuppressNarratives(true).encodeResourceToString(resource), headers, status);
	}
}
