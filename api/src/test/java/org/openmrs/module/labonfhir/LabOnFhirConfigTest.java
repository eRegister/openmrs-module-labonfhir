package org.openmrs.module.labonfhir;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.api.AdministrationService;

/** Which server and credentials the lab client uses. */
public class LabOnFhirConfigTest {

	private static final String BONOLO = "https://cloud.bonolohealth.gov.ls/fhir";

	private AdministrationService administrationService;

	private LabOnFhirConfig config;

	@Before
	public void setUp() throws Exception {
		administrationService = mock(AdministrationService.class);
		config = new LabOnFhirConfig();
		Field field = LabOnFhirConfig.class.getDeclaredField("administrationService");
		field.setAccessible(true);
		field.set(config, administrationService);
		when(administrationService.getGlobalProperty(LabOnFhirConfig.GP_LIS_URL)).thenReturn(BONOLO);
		when(administrationService.getGlobalProperty(LabOnFhirConfig.GP_USER_NAME)).thenReturn("bonolo-user");
		when(administrationService.getGlobalProperty(LabOnFhirConfig.GP_PASSWORD)).thenReturn("bonolo-secret");
	}

	@Test
	public void withoutALabUrl_labOrdersUseTheLisUrlAndItsCredentials_asBefore() {
		assertThat(config.getLabUrl(), equalTo(BONOLO));
		assertThat(config.getLabUserName(), equalTo("bonolo-user"));
		assertThat(config.getLabPassword(), equalTo("bonolo-secret"));
	}

	@Test
	public void separateLabServerWithoutCredentials_getsNoAuthentication_neverTheBonoloCredentials() {
		when(administrationService.getGlobalProperty(LabOnFhirConfig.GP_LAB_URL)).thenReturn(" http://102.37.153.176:8080/fhir ");
		when(administrationService.getGlobalProperty(LabOnFhirConfig.GP_LAB_USER_NAME)).thenReturn("");

		assertThat(config.getLabUrl(), equalTo("http://102.37.153.176:8080/fhir"));
		assertThat(config.getLabUserName(), nullValue());
		assertThat(config.getLabPassword(), nullValue());
	}

	@Test
	public void separateLabServerWithCredentials_usesItsOwn() {
		when(administrationService.getGlobalProperty(LabOnFhirConfig.GP_LAB_URL)).thenReturn("http://lab/fhir");
		when(administrationService.getGlobalProperty(LabOnFhirConfig.GP_LAB_USER_NAME)).thenReturn("lab-user");
		when(administrationService.getGlobalProperty(LabOnFhirConfig.GP_LAB_PASSWORD)).thenReturn("lab-secret");

		assertThat(config.getLabUserName(), equalTo("lab-user"));
		assertThat(config.getLabPassword(), equalTo("lab-secret"));
	}
}
