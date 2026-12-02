package org.openmrs.module.labonfhir.api.hivfollowup;

import org.apache.commons.lang3.StringUtils;

/**
 * Identifier systems of everything LabOnFHIR sends to the HAPI FHIR server, under one base (global
 * property labonfhir.identifierSystemBase, default http://fhir.health.gov.ls/sid/, the namespace of
 * the Bonolo Health CDU FHIR IG). eregister-order-uuid is the IG's own system; the others follow
 * its eregister-* naming for data the IG does not cover. Patient identifier systems are in
 * {@link org.openmrs.module.labonfhir.api.prescription.BonoloConcepts}.
 */
public final class IdentifierSystems {
	
	private final String base;
	
	public IdentifierSystems(String base) {
		String b = StringUtils.trimToEmpty(base);
		this.base = b.endsWith("/") ? b : b + "/";
	}
	
	public String getBase() {
		return base;
	}
	
	/** OpenMRS order UUID (drug and test orders): the Bonolo IG's eregister-order-uuid. */
	public String orderUuid() {
		return base + "eregister-order-uuid";
	}
	
	/** OpenMRS order number, e.g. ORD-651. */
	public String orderNumber() {
		return base + "eregister-order-number";
	}
	
	/** Lab order number as FHIR2 generates it in ServiceRequest.requisition, e.g. BDEP000651. */
	public String labOrderNumber() {
		return base + "eregister-lab-order-number";
	}
	
	public String obsUuid() {
		return base + "eregister-obs-uuid";
	}
	
	public String encounterUuid() {
		return base + "eregister-encounter-uuid";
	}
	
	public String visitUuid() {
		return base + "eregister-visit-uuid";
	}
	
	/** OpenMRS provider UUID, the id FHIR2 gives a Practitioner. */
	public String practitionerUuid() {
		return base + "eregister-provider-uuid";
	}
	
	public String locationUuid() {
		return base + "eregister-location-uuid";
	}
	
	/**
	 * Facility code (location attribute IdentifierSourceName, e.g. B2148). Not the DHIS2 org unit
	 * code.
	 */
	public String facilityCode() {
		return base + "eregister-facility-code";
	}
	
	public String facilityName() {
		return base + "eregister-facility-name";
	}
	
	/** OpenMRS drug UUID, the id FHIR2 gives a Medication. */
	public String medicationUuid() {
		return base + "eregister-drug-uuid";
	}
	
	/** Extension carrying the OpenMRS order action (NEW, REVISE, DISCONTINUE, RENEW). */
	public String orderActionExtension() {
		return "http://fhir.health.gov.ls/eregister/StructureDefinition/order-action";
	}
}
