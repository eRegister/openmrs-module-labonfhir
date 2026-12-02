package org.openmrs.module.labonfhir.api;

import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.commons.lang.StringUtils;
import org.openmrs.Encounter;
import java.util.List;

import org.openmrs.GlobalProperty;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.api.GlobalPropertyListener;
import org.openmrs.event.Event;
import org.openmrs.module.DaemonToken;
import org.openmrs.module.labonfhir.LabOnFhirConfig;
import org.openmrs.module.labonfhir.api.hivfollowup.HivFollowUpConfig;
import org.openmrs.module.labonfhir.api.hivfollowup.HivFollowUpEncounterListener;
import org.openmrs.module.labonfhir.api.prescription.PrescriptionEncounterListener;
import org.openmrs.module.labonfhir.api.event.EncounterCreationListener;
import org.openmrs.module.labonfhir.api.event.OrderCreationListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class LabOrderManager implements GlobalPropertyListener {

	private static final Logger log = LoggerFactory.getLogger(LabOrderManager.class);

	public void setDaemonToken(DaemonToken daemonToken) {
		this.daemonToken = daemonToken;
	}

	private DaemonToken daemonToken;

	@Autowired
	private LabOnFhirConfig config;

	@Autowired
	private EncounterCreationListener encounterListener;

	@Autowired
	private OrderCreationListener orderListener;

	private final AtomicBoolean isRunning = new AtomicBoolean(false);

	@Autowired
	private PrescriptionEncounterListener prescriptionListener;

	private final AtomicBoolean prescriptionsRunning = new AtomicBoolean(false);

	@Autowired
	private HivFollowUpConfig hivFollowUpConfig;

	@Autowired
	private HivFollowUpEncounterListener hivFollowUpListener;

	private final AtomicBoolean hivFollowUpRunning = new AtomicBoolean(false);

	@Override
	public boolean supportsPropertyName(String propertyName) {
		return LabOnFhirConfig.GP_LIS_URL.equals(propertyName);
	}

	@Override
	public void globalPropertyChanged(GlobalProperty newValue) {
		 log.trace("Notified of change to property {}", LabOnFhirConfig.GP_LIS_URL);

		if (StringUtils.isNotBlank((String) newValue.getValue())) {
			enableLisConnector();
		} else {
			disableLisConnector();
		}
	}

	@Override
	public void globalPropertyDeleted(String propertyName) {
		disableLisConnector();
	}

	public void enableLisConnector() {
		enablePrescriptionPush();
		enableHivFollowUpPush();
		log.info("Enabling LIS FHIR Connector for "+config.getLabUpdateTriggerObject());
		if(config.getLabUpdateTriggerObject().equals("Encounter")) {
			encounterListener.setDaemonToken(daemonToken);

			if (!isRunning.get()) {
				Event.subscribe(Encounter.class, Event.Action.CREATED.toString(), encounterListener);
			}
		} else if(config.getLabUpdateTriggerObject().equals("Order")) {
			orderListener.setDaemonToken(daemonToken);

			if (!isRunning.get()) {
				Event.subscribe(Order.class, Event.Action.CREATED.toString(), orderListener);
			}
		} else {
			log.error("Could not enable LIS connection, invalid trigger object: " + config.getLabUpdateTriggerObject());
			return;
		}

		isRunning.set(true);
	}

	/** Bonolo prescriptions: independent of the lab trigger mode; needs labonfhir.activatePrescriptionPush = true. */
	private void enablePrescriptionPush() {
		if (!config.isPrescriptionPushActive() || prescriptionsRunning.get()) {
			return;
		}
		log.info("Enabling Bonolo prescription push");
		prescriptionListener.setDaemonToken(daemonToken);
		Event.subscribe(Encounter.class, Event.Action.CREATED.toString(), prescriptionListener);
		Event.subscribe(Encounter.class, Event.Action.UPDATED.toString(), prescriptionListener);
		prescriptionsRunning.set(true);
	}

	/**
	 * HIV Treatment and Care Follow Up bundles: needs labonfhir.hivFollowUp.activate = true. Every configured concept
	 * must exist: if one does not, this push stays off and the problem is logged as an error (the lab and prescription
	 * pushes are not affected).
	 */
	private void enableHivFollowUpPush() {
		List<String> problems = hivFollowUpConfig.problems();
		if (!hivFollowUpConfig.isActive()) {
			if (!problems.isEmpty()) {
				log.warn("HIV follow-up push is off; its configuration also has problems: {}", problems);
			}
			return;
		}
		if (hivFollowUpRunning.get()) {
			return;
		}
		if (!problems.isEmpty()) {
			log.error("HIV follow-up push NOT enabled, fix these global properties and restart the module: {}", problems);
			return;
		}
		log.info("Enabling HIV follow-up push (form '{}'{})", hivFollowUpConfig.getFormName(),
		    hivFollowUpConfig.isDryRun() ? ", DRY RUN: bundles are written to " + hivFollowUpConfig.getDryRunDirectory() : "");
		hivFollowUpListener.setDaemonToken(daemonToken);
		hivFollowUpListener.start();
		Event.subscribe(Encounter.class, Event.Action.CREATED.toString(), hivFollowUpListener);
		Event.subscribe(Encounter.class, Event.Action.UPDATED.toString(), hivFollowUpListener);
		Event.subscribe(Obs.class, Event.Action.CREATED.toString(), hivFollowUpListener);
		Event.subscribe(Obs.class, Event.Action.VOIDED.toString(), hivFollowUpListener);
		Event.subscribe(Order.class, Event.Action.CREATED.toString(), hivFollowUpListener);
		Event.subscribe(Order.class, Event.Action.VOIDED.toString(), hivFollowUpListener);
		hivFollowUpRunning.set(true);
	}

	private void disableHivFollowUpPush() {
		if (hivFollowUpRunning.getAndSet(false)) {
			Event.unsubscribe(Encounter.class, Event.Action.CREATED, hivFollowUpListener);
			Event.unsubscribe(Encounter.class, Event.Action.UPDATED, hivFollowUpListener);
			Event.unsubscribe(Obs.class, Event.Action.CREATED, hivFollowUpListener);
			Event.unsubscribe(Obs.class, Event.Action.VOIDED, hivFollowUpListener);
			Event.unsubscribe(Order.class, Event.Action.CREATED, hivFollowUpListener);
			Event.unsubscribe(Order.class, Event.Action.VOIDED, hivFollowUpListener);
			hivFollowUpListener.stop();
		}
	}

	private void disablePrescriptionPush() {
		if (prescriptionsRunning.getAndSet(false)) {
			Event.unsubscribe(Encounter.class, Event.Action.CREATED, prescriptionListener);
			Event.unsubscribe(Encounter.class, Event.Action.UPDATED, prescriptionListener);
		}
	}

	public void disableLisConnector() {
		disablePrescriptionPush();
		disableHivFollowUpPush();
		log.info("Disabling LIS FHIR Connector");
		if (isRunning.get() && config.getLabUpdateTriggerObject().equals("Order")) {
			Event.unsubscribe(Order.class, Event.Action.CREATED, orderListener);
		} else if (isRunning.get() && config.getLabUpdateTriggerObject().equals("Encounter")) {
			Event.unsubscribe(Encounter.class, Event.Action.CREATED, encounterListener);
		}
		isRunning.set(false);
	}
}
