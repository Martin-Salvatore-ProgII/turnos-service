package com.example.turnos.shared.infrastructure.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.turnos.TestCatalogConfiguration;
import com.example.turnos.TestCatedraConfiguration;
import com.example.turnos.TestJwtKeysConfiguration;
import com.example.turnos.TestcontainersConfiguration;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Swagger UI se prende solo con SWAGGER_ENABLED (ADR-0083). Apagado, sus rutas exigen token como
 * cualquier otra (RNF-04); prendido, la página y el OpenAPI son públicos, pero las operaciones no.
 */
class SwaggerTest {

	@Nested
	@SpringBootTest
	@AutoConfigureMockMvc
	@Import({ TestcontainersConfiguration.class, TestJwtKeysConfiguration.class, TestCatedraConfiguration.class, TestCatalogConfiguration.class })
	class Disabled {

		@Autowired
		private MockMvc mockMvc;

		@Test
		void apiDocsRequireATokenByDefault() throws Exception {
			mockMvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
		}

		@Test
		void swaggerUiRequiresATokenByDefault() throws Exception {
			mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isUnauthorized());
		}

	}

	@Nested
	@SpringBootTest(properties = { "springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=true" })
	@AutoConfigureMockMvc
	@Import({ TestcontainersConfiguration.class, TestJwtKeysConfiguration.class, TestCatedraConfiguration.class, TestCatalogConfiguration.class })
	class Enabled {

		@Autowired
		private MockMvc mockMvc;

		@Test
		void apiDocsArePublicAndDeclareTheUserJwt() throws Exception {
			mockMvc.perform(get("/v3/api-docs"))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
					.andExpect(jsonPath("$.paths['/api/reservations']").exists());
		}

		@Test
		void swaggerUiIsPublic() throws Exception {
			mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
		}

		@Test
		void operationsStillRequireAToken() throws Exception {
			mockMvc.perform(get("/api/reservations")).andExpect(status().isUnauthorized());
		}

	}

}
