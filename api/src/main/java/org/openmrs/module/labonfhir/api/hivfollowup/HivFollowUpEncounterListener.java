package org.openmrs.module.labonfhir.api.hivfollowup;

import javax.jms.JMSException;
import javax.jms.MapMessage;
import javax.jms.Message;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.api.EncounterService;
import org.openmrs.api.ObsService;
import org.openmrs.api.OrderService;
import org.openmrs.api.context.Daemon;
import org.openmrs.event.EventListener;
import org.openmrs.module.DaemonToken;
import org.openmrs.module.labonfhir.api.prescription.PrescriptionEncounterListener;
import org.openmrs.module.labonfhir.api.prescription.PrescriptionSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Triggers the HIV follow-up bundle of an encounter. Subscribed (by LabOrderManager) to Encounter created/updated,
 * Obs created/voided and Order created/voided events of the OpenMRS event module, the same mechanism the lab and
 * prescription pushes use; no Atom feed polling.
 * <p>
 * One Bahmni save of the form fires many events (the encounter, every obs, every order, and on edit a void plus a
 * create per changed obs). Each event only names its encounter; the encounter is sent once, {@link #DELAY_SECONDS}
 * after its last event, rebuilt from the data as saved then. Whether it belongs to the form is decided by the
 * builder (obs of the form in the encounter).
 * <p>
 * While this push runs, the Bonolo prescription (INT-01) of an encounter waits for it: the prescription listener hands
 * the encounter over ({@link #sendPrescriptionAfter}), and when the timer fires the HIV follow-up bundle is sent first
 * and the prescription right after, in the same thread. The prescription is sent whatever the HIV follow-up outcome
 * (sent, skipped or failed and queued for retry).
 */
@Component("hivFollowUpEncounterListener")
public class HivFollowUpEncounterListener implements EventListener {

	private static final Logger log = LoggerFactory.getLogger(HivFollowUpEncounterListener.class);

	static final long DELAY_SECONDS = 15;

	@Autowired
	@Qualifier("encounterService")
	private EncounterService encounterService;

	@Autowired
	@Qualifier("obsService")
	private ObsService obsService;

	@Autowired
	@Qualifier("orderService")
	private OrderService orderService;

	@Autowired
	private HivFollowUpSender sender;

	@Autowired
	private PrescriptionSender prescriptionSender;

	private DaemonToken daemonToken;

	private ScheduledExecutorService scheduler;

	private final Map<String, ScheduledFuture<?>> pending = new ConcurrentHashMap<>();

	/** Encounters whose prescription is sent after their HIV follow-up bundle. */
	private final Set<String> prescriptionsAfter = ConcurrentHashMap.newKeySet();

	public void setDaemonToken(DaemonToken daemonToken) {
		this.daemonToken = daemonToken;
	}

	public synchronized void start() {
		if (scheduler == null || scheduler.isShutdown()) {
			scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
				Thread t = new Thread(r, "labonfhir-hiv-follow-up");
				t.setDaemon(true);
				return t;
			});
		}
	}

	public synchronized void stop() {
		if (scheduler != null) {
			scheduler.shutdownNow();
			scheduler = null;
		}
		pending.clear();
		if (!prescriptionsAfter.isEmpty()) {
			log.warn("HIV follow-up push stopped; prescriptions of encounters {} were waiting and are not sent",
			    prescriptionsAfter);
		}
		prescriptionsAfter.clear();
	}

	@Override
	public void onMessage(Message message) {
		if (!(message instanceof MapMessage)) {
			return;
		}
		String uuid;
		String className;
		try {
			uuid = ((MapMessage) message).getString("uuid");
			className = ((MapMessage) message).getString("classname");
		}
		catch (JMSException e) {
			log.error("Could not read an event for the HIV follow-up push", e);
			return;
		}
		if (StringUtils.isBlank(uuid)) {
			return;
		}
		// Loading the obs or order needs an OpenMRS session: resolve the encounter in a daemon thread
		Daemon.runInDaemonThread(() -> {
			try {
				String encounterUuid = encounterUuid(className, uuid);
				if (encounterUuid != null) {
					schedule(encounterUuid);
				}
			}
			catch (Exception e) {
				log.error("Failed to handle " + className + " " + uuid + " for the HIV follow-up push", e);
			}
		}, daemonToken);
	}

	/** The encounter an event is about, or null. */
	String encounterUuid(String className, String uuid) {
		String simple = className == null ? "" : className.substring(className.lastIndexOf('.') + 1);
		if (simple.equals(Obs.class.getSimpleName())) {
			Obs obs = obsService.getObsByUuid(uuid);
			return obs == null || obs.getEncounter() == null ? null : obs.getEncounter().getUuid();
		}
		if (simple.endsWith("Order")) {
			Order order = orderService.getOrderByUuid(uuid);
			return order == null || order.getEncounter() == null ? null : order.getEncounter().getUuid();
		}
		Encounter encounter = encounterService.getEncounterByUuid(uuid);
		return encounter == null ? null : encounter.getUuid();
	}

	/** True while the push runs (events are being scheduled). */
	public boolean isRunning() {
		return scheduler != null;
	}

	/**
	 * Sends the encounter's Bonolo prescription after its HIV follow-up bundle, when the encounter's timer fires
	 * (restarting it). Returns false if this push is not running; the caller then sends the prescription itself.
	 */
	public boolean sendPrescriptionAfter(String encounterUuid) {
		if (!isRunning()) {
			return false;
		}
		prescriptionsAfter.add(encounterUuid);
		schedule(encounterUuid);
		return true;
	}

	void schedule(String encounterUuid) {
		ScheduledExecutorService s = scheduler;
		if (s == null) {
			return;
		}
		pending.compute(encounterUuid, (key, previous) -> {
			if (previous != null) {
				previous.cancel(false);
			}
			return s.schedule(() -> fire(key), DELAY_SECONDS, TimeUnit.SECONDS);
		});
	}

	void fire(String encounterUuid) {
		pending.remove(encounterUuid);
		boolean prescription = prescriptionsAfter.remove(encounterUuid);
		Daemon.runInDaemonThread(() -> send(encounterUuid, prescription), daemonToken);
	}

	/** The HIV follow-up bundle, then (if one was handed over) the prescription: in this order, one after the other. */
	void send(String encounterUuid, boolean prescription) {
		try {
			sender.send(encounterUuid);
		}
		catch (Exception e) {
			log.error("HIV follow-up push of encounter {} failed", encounterUuid, e);
		}
		if (!prescription) {
			return;
		}
		try {
			Encounter encounter = encounterService.getEncounterByUuid(encounterUuid);
			if (encounter != null) {
				PrescriptionEncounterListener.encountersToSend(encounter).values().forEach(prescriptionSender::send);
			}
		}
		catch (Exception e) {
			log.error("Bonolo prescription of encounter {} failed after its HIV follow-up push", encounterUuid, e);
		}
	}
}
