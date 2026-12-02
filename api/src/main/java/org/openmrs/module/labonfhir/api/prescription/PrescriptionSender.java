package org.openmrs.module.labonfhir.api.prescription;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.Bundle;
import org.openmrs.Encounter;
import org.openmrs.module.labonfhir.LabOnFhirConfig;
import org.openmrs.module.labonfhir.api.model.FailedTask;
import org.openmrs.module.labonfhir.api.service.LabOnFhirService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Sends one Bonolo prescription (the drug orders of one encounter) to the FHIR server at labonfhir.lisUrl as a
 * transaction Bundle. A failed send is recorded as a FailedTask of type PRESCRIPTION, keyed by encounter uuid, and
 * retried by RetryFailedTasks.
 */
@Component
public class PrescriptionSender {

	private static final Logger log = LoggerFactory.getLogger(PrescriptionSender.class);

	@Autowired
	@Qualifier("labOrderFhirClient")
	private IGenericClient client;

	@Autowired
	@Qualifier("fhirR4")
	private FhirContext ctx;

	@Autowired
	private LabOnFhirConfig config;

	@Autowired
	private CduPublicationBuilder publications;

	@Autowired
	private LabOnFhirService labOnFhirService;

	/**
	 * Builds and sends the prescription of an encounter. Failures are recorded for retry, not thrown.
	 */
	public void send(Encounter encounter) {
		if (!config.isPrescriptionPushActive()) {
			return;
		}
		try {
			sendOrThrow(encounter);
		}
		catch (Exception e) {
			log.error("Failed to send Bonolo prescription of encounter " + encounter.getUuid() + ": "
			        + org.openmrs.module.labonfhir.api.fhir.Codings.describe(e), e);
			FailedTask failed = new FailedTask();
			failed.setTaskType(FailedTask.TYPE_PRESCRIPTION);
			failed.setTaskUuid(encounter.getUuid());
			failed.setError(StringUtils.abbreviate(String.valueOf(e.getMessage()), 255));
			failed.setIsSent(false);
			labOnFhirService.saveOrUpdateFailedTask(failed);
		}
	}

	/**
	 * Builds and sends the prescription of an encounter.
	 *
	 * @return true if a bundle was sent, false if the encounter has nothing to send
	 */
	public boolean sendOrThrow(Encounter encounter) {
		CduPublicationBuilder.Result result = publications.build(encounter);
		if (!result.hasBundles()) {
			log.info("Bonolo prescription of encounter {} not published: {}", encounter.getUuid(), result.getSkipReason());
			return false;
		}
		// INT-01: one transaction per prescription; ifNoneExist makes a re-send after a partial failure harmless
		for (Bundle bundle : result.getBundles()) {
			Bundle response = client.transaction().withBundle(bundle).execute();
			log.info("Published Bonolo prescription of encounter {}: {}", encounter.getUuid(), response.getEntry().stream()
			        .map(e -> e.getResponse().getStatus() + " " + e.getResponse().getLocation())
			        .collect(java.util.stream.Collectors.joining(", ")));
			if (log.isDebugEnabled()) {
				log.debug(ctx.newJsonParser().setPrettyPrint(true).encodeResourceToString(bundle));
			}
		}
		return true;
	}
}
