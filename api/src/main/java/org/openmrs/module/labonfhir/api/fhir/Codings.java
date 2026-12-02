package org.openmrs.module.labonfhir.api.fhir;

import static org.openmrs.module.labonfhir.api.prescription.BonoloConcepts.SYSTEM_CONCEPT;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.OperationOutcome;

/**
 * FHIR2 writes OpenMRS UUIDs as codings without a system (concepts, identifier types). The HAPI FHIR server at
 * labonfhir.lisUrl rejects such resources on write ("HTTP 422 Coding has no system"), although its $validate only
 * warns. Every resource is passed through {@link #addMissingSystems} before it is sent.
 */
public final class Codings {

	private Codings() {
	}

	/**
	 * Identifier.type codings without a system (OpenMRS identifier-type UUIDs) are dropped, keeping the type's text.
	 * Every other coding with a code and no system is an OpenMRS concept UUID and gets the eRegister concept system.
	 */
	public static void addMissingSystems(FhirContext ctx, IBaseResource resource) {
		if (resource == null) {
			return;
		}
		for (Identifier identifier : ctx.newTerser().getAllPopulatedChildElementsOfType(resource, Identifier.class)) {
			if (!identifier.hasType()) {
				continue;
			}
			List<Coding> kept = identifier.getType().getCoding().stream().filter(Coding::hasSystem)
			        .collect(Collectors.toCollection(ArrayList::new));
			identifier.getType().setCoding(kept); // a new list: FHIR2 lists may be unmodifiable
			if (identifier.getType().isEmpty()) {
				identifier.setType(null);
			}
		}
		for (Coding coding : ctx.newTerser().getAllPopulatedChildElementsOfType(resource, Coding.class)) {
			if (!coding.hasSystem() && coding.hasCode()) {
				coding.setSystem(SYSTEM_CONCEPT);
			}
		}
	}

	/** The server's message plus every issue of its OperationOutcome (HAPI's message carries only the first). */
	public static String describe(Exception e) {
		StringBuilder text = new StringBuilder(String.valueOf(e.getMessage()));
		if (e instanceof BaseServerResponseException
		        && ((BaseServerResponseException) e).getOperationOutcome() instanceof OperationOutcome) {
			OperationOutcome outcome = (OperationOutcome) ((BaseServerResponseException) e).getOperationOutcome();
			for (OperationOutcome.OperationOutcomeIssueComponent issue : outcome.getIssue()) {
				String where = issue.getExpression().isEmpty()
				        ? issue.getLocation().stream().map(Object::toString).collect(Collectors.joining(","))
				        : issue.getExpression().get(0).getValue();
				text.append("\n  ").append(issue.getSeverity() == null ? "" : issue.getSeverity().toCode()).append(' ')
				        .append(StringUtils.trimToEmpty(where)).append(": ")
				        .append(StringUtils.trimToEmpty(issue.getDiagnostics()));
			}
		}
		return text.toString();
	}
}
