package org.openmrs.module.labonfhir.api.hivfollowup;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.Order;
import org.openmrs.TestOrder;
import org.openmrs.module.fhir2.api.FhirServiceRequestService;
import org.openmrs.module.labonfhir.api.prescription.BonoloConcepts;

/** Runs on the test patient's Viral Load order ORD-651 and the ServiceRequest/Task FHIR2 serves for it. */
public class LabServiceRequestMapperTest {

	private static final String BASE = "http://fhir.health.gov.ls/sid/";

	private FhirServiceRequestService serviceRequestService;

	private LabServiceRequestMapper mapper;

	private Encounter encounter;

	private TestOrder order;

	@Before
	public void setUp() throws Exception {
		serviceRequestService = mock(FhirServiceRequestService.class);
		mapper = new LabServiceRequestMapper(serviceRequestService, Fixtures.config());
		encounter = Fixtures.encounter("encounter-857d7919.json");
		order = Fixtures.viralLoadOrder(encounter);
		when(serviceRequestService.get(Fixtures.VL_ORDER))
		        .thenAnswer(i -> Fixtures.fhir(ServiceRequest.class, "fhir2-servicerequest-7348814c.json"));
	}

	private ServiceRequest serviceRequest(List<Resource> resources) {
		return resources.stream().filter(r -> r instanceof ServiceRequest).map(r -> (ServiceRequest) r).findFirst()
		        .orElseThrow(() -> new AssertionError("no ServiceRequest"));
	}

	private static String identifier(ServiceRequest request, String system) {
		return request.getIdentifier().stream().filter(i -> system.equals(i.getSystem())).map(Identifier::getValue)
		        .findFirst().orElse(null);
	}

	@Test
	public void addsOrderUuidOrderNumberAndLabOrderNumberIdentifiers() {
		ServiceRequest request = serviceRequest(mapper.map(encounter));

		assertThat(identifier(request, BASE + "eregister-order-uuid"), equalTo(Fixtures.VL_ORDER));
		assertThat(identifier(request, BASE + "eregister-order-number"), equalTo("ORD-651"));
		// as FHIR2 generates it in requisition, which is kept unchanged
		assertThat(identifier(request, BASE + "eregister-lab-order-number"), equalTo("BDEP000651"));
		assertThat(request.getRequisition().getValue(), equalTo("BDEP000651"));
	}

	@Test
	public void keepsFhir2MappingAndAddsAuthoredOnAndConceptSystem() {
		ServiceRequest request = serviceRequest(mapper.map(encounter));

		assertThat(request.getIdElement().getIdPart(), equalTo(Fixtures.VL_ORDER));
		assertThat(request.getIntent(), equalTo(ServiceRequest.ServiceRequestIntent.ORDER));
		assertThat(request.getAuthoredOn(), equalTo(order.getDateActivated()));
		List<String> codings = request.getCode().getCoding().stream().map(c -> c.getSystem() + "|" + c.getCode())
		        .collect(Collectors.toList());
		assertThat(codings, hasItem("http://loinc.org|20447-9"));
		assertThat(codings, hasItem(BonoloConcepts.SYSTEM_CONCEPT + "|" + Fixtures.VL_CONCEPT));
		assertThat(request.getSubject().getReference(), equalTo("Patient/" + Fixtures.PATIENT));
		assertThat(request.getEncounter().getReference(), equalTo("Encounter/" + Fixtures.ENCOUNTER_VL));
		assertThat(request.getRequester().getReference(), equalTo("Practitioner/" + Fixtures.PROVIDER));
	}

	@Test
	public void sendsTheServiceRequestWithoutTheLabTask() {
		// the HAPI server (Bonolo CDU) accepts only CDU fulfilment Tasks
		List<Resource> resources = mapper.map(encounter);

		assertThat(resources, hasSize(1));
		assertThat(resources.get(0), instanceOf(ServiceRequest.class));
	}

	@Test
	public void ignoresVoidedOrdersAndTestsNotConfigured() {
		order.setVoided(true);
		assertThat(mapper.map(encounter), empty());

		order.setVoided(false);
		order.setConcept(Fixtures.coded("aaaaaaaa-0000-0000-0000-000000000000", "Full Blood Count"));
		assertThat(mapper.map(encounter), empty());
	}

	@Test
	public void discontinueOrderResendsTheOrderItStopsAsRevoked() throws Exception {
		TestOrder discontinue = new TestOrder();
		discontinue.setUuid("dddddddd-0000-4000-8000-000000000001");
		discontinue.setAction(Order.Action.DISCONTINUE);
		discontinue.setPreviousOrder(order);
		discontinue.setConcept(order.getConcept());
		discontinue.setVoided(false);
		encounter.getOrders().clear();
		encounter.addOrder(discontinue);

		List<Resource> resources = mapper.map(encounter);

		assertThat(resources, hasSize(1));
		ServiceRequest revoked = serviceRequest(resources);
		assertThat(revoked.getIdElement().getIdPart(), equalTo(Fixtures.VL_ORDER));
		assertThat(revoked.getStatus(), equalTo(ServiceRequest.ServiceRequestStatus.REVOKED));
	}

	@Test
	public void bahmniLabOrderDeclaredAsPlainOrderIsSent() throws Exception {
		// eRegister's "Lab Order" type has java_class_name org.openmrs.Order
		Order plain = new Order();
		plain.setUuid(Fixtures.VL_ORDER);
		Fixtures.setOrderNumber(plain, "ORD-651");
		plain.setAction(Order.Action.NEW);
		plain.setConcept(order.getConcept());
		plain.setDateActivated(order.getDateActivated());
		plain.setVoided(false);
		encounter.getOrders().clear();
		encounter.addOrder(plain);

		assertThat(identifier(serviceRequest(mapper.map(encounter)), BASE + "eregister-order-number"), equalTo("ORD-651"));
	}

	@Test
	public void hibernateProxyOfATestOrderIsSent() {
		Order proxy = mock(Order.class,
		    org.mockito.Mockito.withSettings().extraInterfaces(org.hibernate.proxy.HibernateProxy.class));
		org.hibernate.proxy.LazyInitializer initializer = mock(org.hibernate.proxy.LazyInitializer.class);
		when(((org.hibernate.proxy.HibernateProxy) proxy).getHibernateLazyInitializer()).thenReturn(initializer);
		when(initializer.getImplementation()).thenReturn(order);
		encounter.getOrders().clear();
		encounter.getOrders().add(proxy);

		assertThat(serviceRequest(mapper.map(encounter)).getIdElement().getIdPart(), equalTo(Fixtures.VL_ORDER));
	}

	@Test
	public void noServiceRequestWhenFhir2HasNone() {
		when(serviceRequestService.get(anyString())).thenReturn(null);
		assertThat(mapper.map(encounter), empty());
	}

	@Test
	public void specimenTypeCodingGetsTheConceptSystem() {
		ServiceRequest request = serviceRequest(mapper.map(encounter));
		Coding blood = ((org.hl7.fhir.r4.model.Specimen) request.getContained().get(0)).getType().getCodingFirstRep();
		assertThat(blood.getSystem(), is(BonoloConcepts.SYSTEM_CONCEPT));
	}
}
