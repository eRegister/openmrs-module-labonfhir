package org.openmrs.module.labonfhir.api.scheduler;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Task;
import org.openmrs.Encounter;
import org.openmrs.api.EncounterService;
import org.openmrs.module.labonfhir.api.fhir.Codings;
import org.openmrs.module.labonfhir.api.hivfollowup.HivFollowUpSender;
import org.openmrs.module.labonfhir.api.prescription.PrescriptionSender;
import org.openmrs.module.fhir2.api.FhirTaskService;
import org.openmrs.module.labonfhir.api.event.OrderCreationListener;
import org.openmrs.module.labonfhir.api.model.FailedTask;
import org.openmrs.module.labonfhir.api.service.LabOnFhirService;
import org.openmrs.scheduler.tasks.AbstractTask;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.stereotype.Component;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;

@Component
public class RetryFailedTasks extends AbstractTask implements ApplicationContextAware {
    // slf4j, not commons-logging: on eRegister commons-logging output never reached openmrs.log
    private static final Logger log = LoggerFactory.getLogger(RetryFailedTasks.class);

    private static ApplicationContext applicationContext;
    
    /** Lab Tasks are resent to the lab system (labonfhir.labUrl), as the lab push sends them. */
    @Autowired
    @Qualifier("labFhirClient")
    private IGenericClient client;
    
    @Autowired
    private FhirTaskService fhirTaskService;
    
    @Autowired
    private LabOnFhirService labOnFhirService;

    @Autowired
    @Qualifier("labOrderListener") 
    private  OrderCreationListener orderCreationListener;

    @Autowired
	@Qualifier("fhirR4")
	private FhirContext ctx;

    @Autowired
    private PrescriptionSender prescriptionSender;

    @Autowired
    private EncounterService encounterService;

    @Autowired
    private HivFollowUpSender hivFollowUpSender;
    
    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }
    
    @Override
    public void execute() {
        try {
            applicationContext.getAutowireCapableBeanFactory().autowireBean(this);
        }
        catch (Exception e) {
            log.error("Retry Failed Tasks: could not wire the task", e);
            return;
        }
        try {
            retrySendingFailedTasks();
        }
        catch (Exception e) {
            log.error("Retry Failed Tasks: run aborted", e);
        }
    }

    /*
     * Pending retries are logged at WARN: this server's log.level drops module INFO lines, and a run with pending
     * failures (and its outcome per task) must be visible.
     */
    private void retrySendingFailedTasks() {
        List<FailedTask> failedTasks = labOnFhirService.getAllFailedTasks(false);
        if (failedTasks.isEmpty()) {
            log.info("Retry Failed Tasks: nothing to retry");
            return;
        }
        log.warn("Retry Failed Tasks: " + failedTasks.size() + " pending");
        // HIV follow-up bundles before prescriptions, as when they are first sent (stable: otherwise in list order)
        failedTasks = new java.util.ArrayList<>(failedTasks);
        failedTasks.sort(java.util.Comparator.comparing(
                t -> FailedTask.TYPE_HIV_FOLLOW_UP.equals(t.getTaskType()) ? 0 : 1));

        failedTasks.forEach(failedTask -> {
            if (FailedTask.TYPE_PRESCRIPTION.equals(failedTask.getTaskType())) {
                retryPrescription(failedTask);
                return;
            }
            if (FailedTask.TYPE_HIV_FOLLOW_UP.equals(failedTask.getTaskType())) {
                retryHivFollowUp(failedTask);
                return;
            }
            try {
                Task task = fhirTaskService.get(failedTask.getTaskUuid());
                if (task == null) {
                    log.warn("Retry Failed Tasks: lab Task " + failedTask.getTaskUuid()
                            + " not found in FHIR2; left pending");
                    return;
                }
                Bundle labBundle = orderCreationListener.createLabBundle(task);
                client.transaction().withBundle(labBundle).execute();
                failedTask.setIsSent(true);
                labOnFhirService.saveOrUpdateFailedTask(failedTask);
                log.warn("Retry Failed Tasks: resent lab Task " + failedTask.getTaskUuid() + " ("
                        + labBundle.getEntry().size() + " entries)");
                log.debug(ctx.newJsonParser().setPrettyPrint(true).encodeResourceToString(labBundle));
            }
            catch (Exception e) {
                log.error("Retry Failed Tasks: lab Task " + failedTask.getTaskUuid() + " still failing: "
                        + Codings.describe(e), e);
            }
        });
    }

    /** A failed Bonolo prescription: taskUuid is the encounter uuid. Rebuilt from current data and re-sent. */
    private void retryPrescription(FailedTask failedTask) {
        Encounter encounter = encounterService.getEncounterByUuid(failedTask.getTaskUuid());
        try {
            if (encounter == null || !prescriptionSender.sendOrThrow(encounter)) {
                log.info("Failed prescription " + failedTask.getTaskUuid() + " has nothing to send any more");
            } else {
                log.info("Resent failed prescription of encounter " + failedTask.getTaskUuid());
            }
            failedTask.setIsSent(true);
            labOnFhirService.saveOrUpdateFailedTask(failedTask);
        }
        catch (Exception e) {
            log.error("Retry of prescription " + failedTask.getTaskUuid() + " failed", e);
        }
    }

    /**
     * A failed HIV follow-up bundle: taskUuid is the encounter uuid. Rebuilt from current data and re-sent. Stays
     * pending while the server rejects it or $validate still reports errors.
     */
    private void retryHivFollowUp(FailedTask failedTask) {
        if (!hivFollowUpSender.isLive()) {
            return; // switched off or in dry run: never POST from the retry task
        }
        Encounter encounter = encounterService.getEncounterByUuid(failedTask.getTaskUuid());
        try {
            if (encounter != null) {
                HivFollowUpSender.Outcome outcome = hivFollowUpSender.sendOrThrow(encounter);
                if (outcome.getStatus() == HivFollowUpSender.Status.INVALID) {
                    log.warn("HIV follow-up bundle " + failedTask.getTaskUuid() + " still invalid: " + outcome.getMessage());
                    return;
                }
                log.info("Retried HIV follow-up bundle of encounter " + failedTask.getTaskUuid() + ": "
                        + outcome.getStatus() + " " + outcome.getMessage());
            }
            failedTask.setIsSent(true);
            labOnFhirService.saveOrUpdateFailedTask(failedTask);
        }
        catch (Exception e) {
            log.error("Retry of HIV follow-up bundle " + failedTask.getTaskUuid() + " failed", e);
        }
    }
}
