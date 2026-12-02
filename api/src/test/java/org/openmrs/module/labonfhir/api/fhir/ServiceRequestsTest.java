package org.openmrs.module.labonfhir.api.fhir;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import java.io.InputStream;
import java.util.List;
import java.util.stream.Collectors;

import ca.uhn.fhir.context.FhirContext;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.module.labonfhir.api.hivfollowup.IdentifierSystems;

/** On the ServiceRequest FHIR2 serves for the test patient's Viral Load (ORD-651). */
public class ServiceRequestsTest {

	private static final String BASE = "http://fhir.health.gov.ls/sid/";

	private static final IdentifierSystems SYSTEMS = new IdentifierSystems(BASE);

	private ServiceRequest request;

	@Before
	public void setUp() throws Exception {
		try (InputStream in = getClass().getResourceAsStream("/hivfollowup/fhir2-servicerequest-7348814c.json")) {
			request = FhirContext.forR4().newJsonParser().parseResource(ServiceRequest.class, in);
		}
	}

	@Test
	public void localIdentifierSystemsBecomeUrisAndValuesAreKept() {
		ServiceRequests.normalize(request, SYSTEMS);

		List<String> identifiers = request.getIdentifier().stream().map(i -> i.getSystem() + "|" + i.getValue())
		        .collect(Collectors.toList());
		assertThat(identifiers, contains(BASE + "eregister-order-uuid|7348814c-5f8c-44ea-bf0c-c35bea508022",
		    BASE + "eregister-facility-name|Leseli Medi Clinic", BASE + "eregister-facility-code|B2148"));
		assertThat(request.getRequisition().getSystem(), equalTo(BASE + "eregister-lab-order-number"));
		assertThat(request.getRequisition().getValue(), equalTo("BDEP000651"));
	}

	@Test
	public void duplicatesAfterMappingAreDropped() {
		request.addIdentifier().setSystem(BASE + "eregister-order-uuid").setValue("7348814c-5f8c-44ea-bf0c-c35bea508022");

		ServiceRequests.normalize(request, SYSTEMS);

		assertThat(request.getIdentifier(), hasSize(3));
	}

	@Test
	public void containedSpecimenIsReferencedOnce() {
		ServiceRequests.normalize(request, SYSTEMS);
		ServiceRequests.normalize(request, SYSTEMS);

		List<String> specimens = request.getSpecimen().stream().map(Reference::getReference).collect(Collectors.toList());
		assertThat(specimens, contains("#" + request.getContained().get(0).getIdElement().getIdPart()));
	}

	@Test
	public void containedSpecimenGetsAStableIdSoAResendIsUnchanged() {
		ServiceRequest other = request.copy();
		other.getContained().get(0).setId("f0a42fb9-63b4-4e2c-b347-db4beb811e9b"); // FHIR2's next random id
		other.setSpecimen(null);
		other.addSpecimen(new Reference("#f0a42fb9-63b4-4e2c-b347-db4beb811e9b"));

		ServiceRequests.normalize(request, SYSTEMS);
		ServiceRequests.normalize(other, SYSTEMS);

		assertThat(request.getContained().get(0).getIdElement().getIdPart(), equalTo("specimen"));
		assertThat(request.getSpecimen().stream().map(Reference::getReference).collect(Collectors.toList()),
		    contains("#specimen"));
		FhirContext ctx = FhirContext.forR4();
		assertThat(ctx.newJsonParser().encodeResourceToString(other),
		    equalTo(ctx.newJsonParser().encodeResourceToString(request)));
	}

	@Test
	public void absoluteSystemsAreLeftAloneAndOtherLabelsGetASlug() {
		assertThat(ServiceRequests.absoluteSystem("http://loinc.org", SYSTEMS), equalTo("http://loinc.org"));
		assertThat(ServiceRequests.absoluteSystem("urn:oid:1.2.3", SYSTEMS), equalTo("urn:oid:1.2.3"));
		assertThat(ServiceRequests.absoluteSystem("eRegister Lab Order Number", SYSTEMS), equalTo(BASE + "eregister-lab-order-number"));
		assertThat(ServiceRequests.absoluteSystem("Some Local ID", SYSTEMS), equalTo(BASE + "eregister-some-local-id"));
	}
}
