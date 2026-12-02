package org.openmrs.module.labonfhir.api.hivfollowup;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Matchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Collections;

import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.Order;
import org.openmrs.api.EncounterService;
import org.openmrs.module.labonfhir.api.prescription.PrescriptionSender;

public class HivFollowUpEncounterListenerTest {

	private static final String ENCOUNTER = "78b840ec-0000-4000-8000-000000000001";

	private HivFollowUpEncounterListener listener;

	private HivFollowUpSender hivSender;

	private PrescriptionSender prescriptionSender;

	private Encounter encounter;

	@Before
	public void setUp() throws Exception {
		listener = new HivFollowUpEncounterListener();
		hivSender = mock(HivFollowUpSender.class);
		prescriptionSender = mock(PrescriptionSender.class);
		EncounterService encounterService = mock(EncounterService.class);
		set("sender", hivSender);
		set("prescriptionSender", prescriptionSender);
		set("encounterService", encounterService);

		encounter = new Encounter();
		encounter.setUuid(ENCOUNTER);
		DrugOrder order = new DrugOrder();
		order.setAction(Order.Action.NEW);
		order.setEncounter(encounter);
		encounter.setOrders(Collections.singleton(order));
		when(encounterService.getEncounterByUuid(ENCOUNTER)).thenReturn(encounter);
	}

	private void set(String name, Object value) throws Exception {
		Field field = HivFollowUpEncounterListener.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(listener, value);
	}

	@Test
	public void sendsTheHivFollowUpBundleBeforeThePrescription() {
		listener.send(ENCOUNTER, true);

		InOrder order = inOrder(hivSender, prescriptionSender);
		order.verify(hivSender).send(ENCOUNTER);
		order.verify(prescriptionSender).send(encounter);
	}

	@Test
	public void sendsThePrescriptionEvenIfTheHivFollowUpPushThrows() {
		doThrow(new IllegalStateException("server down")).when(hivSender).send(ENCOUNTER);

		listener.send(ENCOUNTER, true);

		verify(prescriptionSender).send(encounter);
	}

	@Test
	public void sendsNoPrescriptionUnlessOneWasHandedOver() {
		listener.send(ENCOUNTER, false);

		verify(hivSender).send(ENCOUNTER);
		verify(prescriptionSender, never()).send(any(Encounter.class));
	}

	@Test
	public void refusesThePrescriptionWhenNotRunning_andTakesItWhenRunning() {
		assertThat(listener.sendPrescriptionAfter(ENCOUNTER), is(false));

		listener.start();
		try {
			assertThat(listener.sendPrescriptionAfter(ENCOUNTER), is(true));
		}
		finally {
			listener.stop();
		}
	}
}
