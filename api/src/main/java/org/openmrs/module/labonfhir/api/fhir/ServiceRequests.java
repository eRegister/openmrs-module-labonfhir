package org.openmrs.module.labonfhir.api.fhir;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.Specimen;
import org.openmrs.module.labonfhir.api.hivfollowup.IdentifierSystems;

/**
 * Makes the ServiceRequest FHIR2 builds on eRegister acceptable to the HAPI FHIR server at
 * labonfhir.lisUrl, which rejects on write:
 * <ul>
 * <li>identifier systems that are not URIs ("ServiceReq_id", "Facility_name", "Facility_code",
 * requisition "eRegister Lab order number"): mapped to URIs under the identifier system base;</li>
 * <li>a contained Specimen that nothing references (dom-3): ServiceRequest.specimen points to it.</li>
 * <li>a contained Specimen's random id: replaced by a stable local id ("specimen"), so an unchanged
 * order does not become a new version on every send.</li>
 * </ul>
 * Values are not changed. Used by the lab push and the HIV follow-up push.
 */
public final class ServiceRequests {
	
	private ServiceRequests() {
	}
	
	public static void normalize(ServiceRequest request, IdentifierSystems systems) {
		// keyed by system|value: mapping can make two identifiers the same (ServiceReq_id and order-uuid)
		Map<String, Identifier> identifiers = new LinkedHashMap<>();
		for (Identifier identifier : request.getIdentifier()) {
			Identifier copy = identifier.copy();
			copy.setSystem(absoluteSystem(copy.getSystem(), systems));
			identifiers.putIfAbsent(copy.getSystem() + "|" + copy.getValue(), copy);
		}
		request.setIdentifier(new ArrayList<>(identifiers.values()));

		if (request.hasRequisition() && request.getRequisition().hasSystem()) {
			request.getRequisition().setSystem(absoluteSystem(request.getRequisition().getSystem(), systems));
		}

		// FHIR2 gives a contained Specimen a new random id each time: a stable local id keeps an unchanged
		// order unchanged on the server (no new version on every resend)
		int n = 0;
		for (Resource contained : request.getContained()) {
			if (contained instanceof Specimen) {
				String old = "#" + contained.getIdElement().getIdPart();
				String id = ++n == 1 ? "specimen" : "specimen-" + n;
				contained.setId(id);
				for (Reference specimen : request.getSpecimen()) {
					if (old.equals(specimen.getReference())) {
						specimen.setReference("#" + id);
					}
				}
			}
		}

		List<String> referenced = new ArrayList<>();
		for (Reference specimen : request.getSpecimen()) {
			referenced.add(specimen.getReference());
		}
		for (Resource contained : request.getContained()) {
			String local = "#" + contained.getIdElement().getIdPart();
			if (contained instanceof Specimen && !referenced.contains(local)) {
				request.addSpecimen(new Reference(local));
			}
		}
	}
	
	/** A URI system unchanged; a local label mapped to a URI under the identifier system base. */
	static String absoluteSystem(String system, IdentifierSystems systems) {
		if (StringUtils.isBlank(system) || system.contains("://") || system.startsWith("urn:")) {
			return system;
		}
		String key = system.trim().toLowerCase(Locale.ENGLISH).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
		switch (key) {
			case "servicereq-id":
				return systems.orderUuid();
			case "facility-code":
				return systems.facilityCode();
			case "facility-name":
				return systems.facilityName();
			case "eregister-lab-order-number":
				return systems.labOrderNumber();
			default:
				return systems.getBase() + "eregister-" + key;
		}
	}
}
