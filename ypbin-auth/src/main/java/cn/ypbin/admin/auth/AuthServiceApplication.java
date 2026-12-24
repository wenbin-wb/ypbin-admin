/*
 * Copyright (c) 2026-present ypbin-admin authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package cn.ypbin.admin.auth;

import cn.ypbin.admin.common.config.WechatMiniappMultiProperties;
import cn.ypbin.admin.common.ingest.RemoteIngestClientConfiguration;
import cn.ypbin.admin.common.provider.IpLocationConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Auth 服务启动器（微服务版）。
 *
 * @author wenbin
 * @since 2026-09-01
 */
@SpringBootApplication(scanBasePackages = {"cn.ypbin.admin.auth", "cn.ypbin.admin.system.api"})
@Import({RemoteIngestClientConfiguration.class, IpLocationConfiguration.class})
@EnableFeignClients(basePackages = "cn.ypbin.admin.system.api.feign")
@EnableConfigurationProperties(WechatMiniappMultiProperties.class)
@EnableScheduling
public class AuthServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuthServiceApplication.class, args);
    }
}
