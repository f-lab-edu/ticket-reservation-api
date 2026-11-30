package com.ticketing.reservation.reservation.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReservationExpiryProperties.class)
public class ReservationExpiryConfig {}
