package com.yuemo.ai.chat.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

/**
 * 基础设施层配置。
 * <p>
 * 基础设施层的 Bean 统一通过 {@code @Component} 构造器注入，本类仅保留无法用注解表达的配置 Bean。
 * </p>
 */
@Configuration
public class CorsConfig {

	/**
	 * 全局 CORS 放行（WebFlux reactive 版本）。
	 * <p>
	 * 桌面端本地部署：前端 dev server（localhost:5173）与后端（127.0.0.1:8080）跨端口，需放行 CORS。 生产打包后前端跑在
	 * Electron file:// 协议下，本身无跨域问题，此配置对生产环境无害。 覆盖 SSE 流式接口（/chat/**）等所有路由。
	 * </p>
	 */
	@Bean
	public CorsWebFilter corsWebFilter() {
		CorsConfiguration config = new CorsConfiguration();
		config.addAllowedOriginPattern("*");
		config.addAllowedMethod("*");
		config.addAllowedHeader("*");
		config.setAllowCredentials(true);
		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/**", config);
		return new CorsWebFilter(source);
	}

}
