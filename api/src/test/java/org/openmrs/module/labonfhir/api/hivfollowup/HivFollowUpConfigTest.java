package org.openmrs.module.labonfhir.api.hivfollowup;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.Matchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.List;

import org.hl7.fhir.r4.model.Coding;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.api.AdministrationService;
import org.openmrs.api.ConceptService;
import org.openmrs.module.labonfhir.LabOnFhirConfig;

public class HivFollowUpConfigTest {

	private AdministrationService administrationService;

	private ConceptService conceptService;

	private HivFollowUpConfig config;

	@Before
	public void setUp() throws Exception {
		administrationService = mock(AdministrationService.class);
		conceptService = mock(ConceptService.class);
		config = new HivFollowUpConfig();
		set("administrationService", administrationService);
		set("conceptService", conceptService);
		set("labOnFhirConfig", mock(LabOnFhirConfig.class));
		when(conceptService.getConceptByUuid(anyString())).thenAnswer(i -> {
			Concept c = new Concept();
			c.setUuid((String) i.getArguments()[0]);
			return c;
		});
	}

	private void set(String name, Object value) throws Exception {
		Field field = HivFollowUpConfig.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(config, value);
	}

	@Test
	public void defaultsResolve() {
		assertThat(config.problems(), empty());
		assertThat(config.getBonoloFieldUuids(), hasSize(10));
		assertThat(config.getFormFieldUuids(), contains("88489023-783b-4021-b7a9-05ca9877bf67"));
		assertThat(config.getFormName(), equalTo("HIV Treatment and Care Follow Up 2026"));
	}

	@Test
	public void reportsConceptsThatDoNotExistOrAreRetired() {
		when(conceptService.getConceptByUuid("f1e0d69f-130e-41c3-8523-478ed5d889bb")).thenReturn(null);
		Concept retired = new Concept();
		retired.setRetired(true);
		when(conceptService.getConceptByUuid("96d64908-3423-4c3b-b8a1-c57fac8968bd")).thenReturn(retired);

		List<String> problems = config.problems();

		assertThat(problems, hasSize(2));
		assertThat(problems.get(0), containsString("no concept with uuid f1e0d69f-130e-41c3-8523-478ed5d889bb"));
		assertThat(problems.get(1), containsString("96d64908-3423-4c3b-b8a1-c57fac8968bd is retired"));
	}

	@Test
	public void fieldListIsTrimmedAndDeduplicated() {
		when(administrationService.getGlobalProperty(HivFollowUpConfig.GP_BONOLO_FIELDS)).thenReturn(" a , b,,a ");
		assertThat(config.getBonoloFieldUuids(), contains("a", "b"));
	}

	@Test
	public void categoryWithOrWithoutSystem() {
		Coding local = HivFollowUpConfig.parseCategory("http://health.gov.ls/fhir/CodeSystem/x|bonolo")
		        .getCodingFirstRep();
		assertThat(local.getSystem(), equalTo("http://health.gov.ls/fhir/CodeSystem/x"));
		assertThat(local.getCode(), equalTo("bonolo"));
		Coding hl7 = HivFollowUpConfig.parseCategory("survey").getCodingFirstRep();
		assertThat(hl7.getSystem(), equalTo(HivFollowUpConfig.OBSERVATION_CATEGORY_SYSTEM));
		assertThat(hl7.getCode(), equalTo("survey"));
	}

	@Test
	public void identifierSystemsShareOneBase() {
		IdentifierSystems systems = new IdentifierSystems("http://fhir.health.gov.ls/sid");
		// the Bonolo IG's own system
		assertThat(systems.orderUuid(), equalTo("http://fhir.health.gov.ls/sid/eregister-order-uuid"));
		assertThat(systems.facilityCode(), equalTo("http://fhir.health.gov.ls/sid/eregister-facility-code"));
		assertThat(HivFollowUpConfig.DEFAULT_IDENTIFIER_SYSTEM_BASE, equalTo("http://fhir.health.gov.ls/sid/"));
	}
}
