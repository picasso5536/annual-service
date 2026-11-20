package com.company.leave.mail;

import com.company.leave.employee.repository.EmployeeRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;

/**
 * 앱의 {@link JavaMailSender} 빈(Spring Boot 가 만드는 것)을 {@link SystemAdminRecipientFilter} 로 감싼다(2026-11-19).
 * 메일을 보내는 모든 서비스가 이 빈을 받으므로, 시스템 관리자에게 메일이 가지 않는 규칙이 지금과 앞으로의 메일에 한 곳에서 걸린다.
 *
 * <p>빈 후처리기는 다른 빈보다 먼저 만들어지므로 static 으로 두고, 직원 저장소는 처음 보낼 때 꺼낸다(미리 만들면 저장소가
 * 프록시·트랜잭션 처리를 받지 못한다).
 */
@Configuration(proxyBeanMethods = false)
public class SystemAdminMailGuardConfig {

    @Bean
    static BeanPostProcessor systemAdminMailGuard(ObjectProvider<EmployeeRepository> employees) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof JavaMailSender sender && !(bean instanceof SystemAdminRecipientFilter)) {
                    return new SystemAdminRecipientFilter(sender, employees::getObject);
                }
                return bean;
            }
        };
    }
}
