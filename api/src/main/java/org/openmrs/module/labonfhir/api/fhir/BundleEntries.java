package org.openmrs.module.labonfhir.api.fhir;

import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Resource;

/**
 * Transaction entries for the lab and prescription pushes, which PUT each resource by id (Type/id)
 * and refer to other entries as Type/id. HAPI FHIR (8.x) rejects a transaction whose entries have
 * no fullUrl ("HTTP 422 Bundle entry missing fullUrl"), so each entry gets the resource's absolute
 * URL on the receiving server: then the relative Type/id references resolve against the same base,
 * as the FHIR spec requires.
 */
public final class BundleEntries {
	
	private static final Pattern UUID = Pattern
	        .compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
	
	private BundleEntries() {
	}
	
	/** Adds the resource as "PUT Type/id" with fullUrl = &lt;serverBase&gt;/Type/id. */
	public static Bundle.BundleEntryComponent addPut(Bundle bundle, Resource resource, String serverBase) {
		String url = resource.fhirType() + "/" + resource.getIdElement().getIdPart();
		Bundle.BundleEntryComponent entry = bundle.addEntry();
		entry.setFullUrl(fullUrl(serverBase, resource));
		entry.setResource(resource);
		entry.getRequest().setMethod(Bundle.HTTPVerb.PUT).setUrl(url);
		return entry;
	}
	
	/**
	 * &lt;serverBase&gt;/Type/id; without a server base (not expected: labonfhir.lisUrl always has
	 * a value) the id as a urn:uuid, which is valid only for UUID ids.
	 */
	static String fullUrl(String serverBase, Resource resource) {
		String id = resource.getIdElement().getIdPart();
		String base = StringUtils.removeEnd(StringUtils.trimToEmpty(serverBase), "/");
		if (!base.isEmpty()) {
			return base + "/" + resource.fhirType() + "/" + id;
		}
		return id != null && UUID.matcher(id).matches() ? "urn:uuid:" + id.toLowerCase() : null;
	}
}
