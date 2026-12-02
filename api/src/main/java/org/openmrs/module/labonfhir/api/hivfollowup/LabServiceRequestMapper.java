package org.openmrs.module.labonfhir.api.hivfollowup;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.openmrs.Encounter;
import org.openmrs.Order;
import org.openmrs.DrugOrder;
import org.openmrs.module.fhir2.api.FhirServiceRequestService;
import org.openmrs.module.labonfhir.api.fhir.ServiceRequests;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Lab test orders of the encounter (those in labonfhir.orderTestUuids, e.g. the Viral Load) as ServiceRequests.
 * <p>
 * Reuses the lab push's mapping: the ServiceRequest comes from FHIR2 (code with LOINC/DISA mappings, requisition = the
 * eRegister lab order number as FHIR2 generates it, e.g. BDEP000651, supporting info) and is sent with PUT by id, as
 * the lab push sends it. This adds: identifiers for the order UUID, the OpenMRS order number and the lab order
 * number, each with its own system; authoredOn; and the eRegister system on concept UUID codings. The lab push's
 * Task is not sent: the HAPI server (Bonolo CDU) accepts only CDU fulfilment Tasks.
 */
@Component
public class LabServiceRequestMapper {

	private static final Logger log = LoggerFactory.getLogger(LabServiceRequestMapper.class);

	@Autowired
	private FhirServiceRequestService serviceRequestService;

	@Autowired
	private HivFollowUpConfig config;


	public LabServiceRequestMapper() {
	}

	LabServiceRequestMapper(FhirServiceRequestService serviceRequestService, HivFollowUpConfig config) {
		this.serviceRequestService = serviceRequestService;
		this.config = config;
	}

	/**
	 * Non-voided orders of the encounter, other than drug orders, whose concept is a configured lab test. Matched by
	 * concept rather than by class: Bahmni's "Lab Order" type is declared as org.openmrs.Order.
	 */
	public List<Order> labOrders(Encounter encounter) {
		List<String> tests = config.getLabTestConceptUuids();
		return encounter.getOrders().stream().map(Orders::unproxy).filter(o -> !(o instanceof DrugOrder))
		        .filter(o -> !o.getVoided())
		        .filter(o -> o.getConcept() != null && tests.contains(o.getConcept().getUuid()))
		        .sorted((a, b) -> a.getUuid().compareTo(b.getUuid())).collect(Collectors.toList());
	}

	/** ServiceRequests (and their existing Tasks) for the lab orders of the encounter. */
	public List<Resource> map(Encounter encounter) {
		IdentifierSystems systems = config.getIdentifierSystems();
		List<Resource> resources = new ArrayList<>();
		for (Order order : labOrders(encounter)) {
			if (order.getAction() == Order.Action.DISCONTINUE) {
				// The discontinue order is not a request; the request it stops is re-sent as revoked
				Order previous = order.getPreviousOrder() == null ? null : Orders.unproxy(order.getPreviousOrder());
				if (previous != null) {
					ServiceRequest revoked = serviceRequest(previous, systems);
					if (revoked != null) {
						revoked.setStatus(ServiceRequest.ServiceRequestStatus.REVOKED);
						resources.add(revoked);
					}
				}
				continue;
			}
			ServiceRequest request = serviceRequest(order, systems);
			if (request == null) {
				continue;
			}
			if (order.getAction() == Order.Action.REVISE && order.getPreviousOrder() != null) {
				request.addReplaces().setIdentifier(
				    new Identifier().setSystem(systems.orderUuid()).setValue(order.getPreviousOrder().getUuid()));
			}
			resources.add(request); // without the lab push's Task: the HAPI server accepts only CDU fulfilment Tasks
		}
		return resources;
	}

	ServiceRequest serviceRequest(Order order, IdentifierSystems systems) {
		ServiceRequest request = serviceRequestService.get(order.getUuid());
		if (request == null) {
			log.warn("FHIR2 returned no ServiceRequest for order {}; not sent", order.getUuid());
			return null;
		}
		request.setId(order.getUuid());
		ServiceRequests.normalize(request, systems);
		addIdentifiers(request, order, systems);
		if (order.getDateActivated() != null) {
			request.setAuthoredOn(order.getDateActivated());
		}
		request.setIntent(ServiceRequest.ServiceRequestIntent.ORDER);
		ConceptCodings.addConceptSystem(request.getCode());
		for (Resource contained : request.getContained()) {
			if (contained instanceof org.hl7.fhir.r4.model.Specimen) {
				ConceptCodings.addConceptSystem(((org.hl7.fhir.r4.model.Specimen) contained).getType());
			}
		}
		return request;
	}

	static void addIdentifiers(ServiceRequest request, Order order, IdentifierSystems systems) {
		request.setIdentifier(Identifiers.without(request.getIdentifier(), systems.orderUuid(), systems.orderNumber(),
		    systems.labOrderNumber()));
		request.addIdentifier().setSystem(systems.orderUuid()).setValue(order.getUuid());
		if (StringUtils.isNotBlank(order.getOrderNumber())) {
			request.addIdentifier().setSystem(systems.orderNumber()).setValue(order.getOrderNumber());
		}
		String labOrderNumber = request.hasRequisition() ? request.getRequisition().getValue() : null;
		if (StringUtils.isBlank(labOrderNumber)) {
			labOrderNumber = order.getAccessionNumber();
		}
		if (StringUtils.isNotBlank(labOrderNumber)) {
			Identifier identifier = request.addIdentifier().setSystem(systems.labOrderNumber())
			        .setValue(labOrderNumber.trim());
			identifier.getType().addCoding(
			    new Coding("http://terminology.hl7.org/CodeSystem/v2-0203", "ACSN", "Accession ID"));
		}
	}
}
