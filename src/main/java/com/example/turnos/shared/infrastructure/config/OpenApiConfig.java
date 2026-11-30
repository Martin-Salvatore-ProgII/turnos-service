package com.example.turnos.shared.infrastructure.config;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.context.annotation.Configuration;

/**
 * Datos del OpenAPI que springdoc genera a partir de los controllers, para Swagger UI (ADR-0083).
 * Declara el JWT de usuario como esquema de seguridad: el botón "Authorize" de Swagger UI lo agrega
 * como "Authorization: Bearer ..." en cada pedido. Solo describe la API; quién puede entrar lo sigue
 * decidiendo SecurityConfig.
 */
@Configuration
@OpenAPIDefinition(
		info = @Info(title = "Servicio de turnos", version = "v1", description = "Registro, inicio de sesión, disponibilidad y reservas. El JWT se obtiene con POST /api/authenticate."),
		security = @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME))
@SecurityScheme(name = OpenApiConfig.BEARER_SCHEME, type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
public class OpenApiConfig {

	static final String BEARER_SCHEME = "bearerAuth";

}
