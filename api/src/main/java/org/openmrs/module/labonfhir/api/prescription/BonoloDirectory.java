package org.openmrs.module.labonfhir.api.prescription;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import org.hl7.fhir.r4.model.Bundle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Finds the master data the Bonolo server already holds, by business identifier: facility and CDU Organizations
 * (http://fhir.health.gov.ls/sid/dhis2-org-unit) and Collect &amp; Go pickup Locations
 * (http://fhir.health.gov.ls/sid/pickup-point-code). INT-01 bundles reference them; they are never created here.
 * Found references are cached for the life of the module.
 */
@Component
public class BonoloDirectory {

	public static final String SYSTEM_ORG_UNIT = "http://fhir.health.gov.ls/sid/dhis2-org-unit";

	public static final String SYSTEM_PICKUP_POINT = "http://fhir.health.gov.ls/sid/pickup-point-code";

	private final Map<String, String> cache = new ConcurrentHashMap<>();

	@Autowired
	@Qualifier("labOrderFhirClient")
	private IGenericClient client;

	public String organization(String orgUnitCode) {
		return reference("Organization", SYSTEM_ORG_UNIT, orgUnitCode);
	}

	public String pickupPoint(String pickupPointCode) {
		return reference("Location", SYSTEM_PICKUP_POINT, pickupPointCode);
	}

	/**
	 * @return "Type/id" of the one resource with that identifier
	 * @throws IllegalStateException when the server has none or several: the prescription cannot be published until
	 *             the Bonolo side registers it
	 */
	String reference(String type, String system, String value) {
		String key = type + "|" + system + "|" + value;
		String cached = cache.get(key);
		if (cached != null) {
			return cached;
		}
		Bundle found = client.search().forResource(type)
		        .where(new TokenClientParam("identifier").exactly().systemAndCode(system, value)).returnBundle(Bundle.class)
		        .execute();
		if (found.getEntry().size() != 1) {
			throw new IllegalStateException(type + " with identifier " + system + "|" + value
			        + (found.getEntry().isEmpty() ? " is not registered on the Bonolo server"
			                : " is registered " + found.getEntry().size() + " times on the Bonolo server"));
		}
		String reference = type + "/" + found.getEntryFirstRep().getResource().getIdElement().getIdPart();
		cache.put(key, reference);
		return reference;
	}
}
