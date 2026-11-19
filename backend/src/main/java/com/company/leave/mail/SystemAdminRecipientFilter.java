package com.company.leave.mail;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import jakarta.mail.Address;
import jakarta.mail.Message.RecipientType;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessagePreparator;

/**
 * 모든 메일이 지나는 {@link JavaMailSender} 를 감싸, 시스템 관리자(SYSTEM_ADMIN 권한 줄이 있는 직원)의 주소를 받는 사람·참조·숨은
 * 참조에서 뺀다(2026-11-19 사용자 결정). 남는 사람이 없으면 보내지 않는다. 앱 알림은 이 경로를 지나지 않으므로 그대로 간다.
 *
 * <p>지금은 시스템 계정 아이디에 "@"가 없어 원래도 메일이 가지 않지만, 아이디·주소가 바뀌어도 새지 않게 메일을 보내는 한 곳에서 막는다.
 * 새 메일 기능도 {@code JavaMailSender} 빈을 쓰는 한 따로 할 일이 없다({@link SystemAdminMailGuardConfig} 가 빈을 감싼다).
 *
 * <ul>
 *   <li>판단은 아이디가 아니라 권한으로 한다: 받는 주소를 이메일 지문({@link EmployeeRepository#findByEmail})으로 찾아, 그 직원 ID 가
 *       SYSTEM_ADMIN 권한 줄의 직원 ID 에 있으면 뺀다. 이메일 칸은 암호문이라 SQL 에서 비교하지 않는다.</li>
 *   <li>직원으로 찾을 수 없는 주소(보내는 주소 등)는 그대로 둔다.</li>
 *   <li>확인 중 DB 오류가 나면 보내지 않고 메일 실패({@link MailPreparationException})로 돌려준다(새는 쪽보다 안 가는 쪽).</li>
 *   <li>로그에는 뺀 사람 수만 쓴다(이름·주소 금지).</li>
 * </ul>
 */
public class SystemAdminRecipientFilter implements JavaMailSender {

    private static final Logger log = LoggerFactory.getLogger(SystemAdminRecipientFilter.class);
    private static final RecipientType[] TYPES = {RecipientType.TO, RecipientType.CC, RecipientType.BCC};

    private final JavaMailSender delegate;
    private final Supplier<EmployeeRepository> employees;

    /**
     * @param delegate  실제로 보내는 메일 발송기
     * @param employees 직원 조회(빈 후처리 단계에서 저장소를 미리 만들지 않도록 처음 보낼 때 꺼낸다)
     */
    public SystemAdminRecipientFilter(JavaMailSender delegate, Supplier<EmployeeRepository> employees) {
        this.delegate = delegate;
        this.employees = employees;
    }

    @Override
    public MimeMessage createMimeMessage() {
        return delegate.createMimeMessage();
    }

    @Override
    public MimeMessage createMimeMessage(InputStream contentStream) throws MailException {
        return delegate.createMimeMessage(contentStream);
    }

    @Override
    public void send(MimeMessage mimeMessage) throws MailException {
        send(new MimeMessage[] {mimeMessage});
    }

    @Override
    public void send(MimeMessage... mimeMessages) throws MailException {
        Set<Long> adminIds = adminIds();
        List<MimeMessage> kept = new ArrayList<>();
        for (MimeMessage message : mimeMessages) {
            if (keepNonAdmins(message, adminIds)) {
                kept.add(message);
            }
        }
        // 한 통이면 한 통짜리 send 로 넘긴다(감싸기 전과 같은 호출)
        if (kept.size() == 1) {
            delegate.send(kept.get(0));
        } else if (!kept.isEmpty()) {
            delegate.send(kept.toArray(new MimeMessage[0]));
        }
    }

    @Override
    public void send(MimeMessagePreparator mimeMessagePreparator) throws MailException {
        send(new MimeMessagePreparator[] {mimeMessagePreparator});
    }

    @Override
    public void send(MimeMessagePreparator... mimeMessagePreparators) throws MailException {
        // 준비한 뒤에 받는 사람을 걸러야 하므로 여기서 메일을 만든다(JavaMailSenderImpl 과 같은 예외로 감싼다)
        List<MimeMessage> messages = new ArrayList<>();
        for (MimeMessagePreparator preparator : mimeMessagePreparators) {
            MimeMessage message = createMimeMessage();
            try {
                preparator.prepare(message);
            } catch (MailException ex) {
                throw ex;
            } catch (MessagingException ex) {
                throw new MailParseException(ex);
            } catch (Exception ex) {
                throw new MailPreparationException(ex);
            }
            messages.add(message);
        }
        send(messages.toArray(new MimeMessage[0]));
    }

    @Override
    public void send(SimpleMailMessage simpleMessage) throws MailException {
        send(new SimpleMailMessage[] {simpleMessage});
    }

    @Override
    public void send(SimpleMailMessage... simpleMessages) throws MailException {
        Set<Long> adminIds = adminIds();
        List<SimpleMailMessage> kept = new ArrayList<>();
        for (SimpleMailMessage original : simpleMessages) {
            SimpleMailMessage copy = new SimpleMailMessage(original);
            int removed = 0;
            String[] to = withoutAdmins(original.getTo(), adminIds);
            String[] cc = withoutAdmins(original.getCc(), adminIds);
            String[] bcc = withoutAdmins(original.getBcc(), adminIds);
            removed += count(original.getTo()) - count(to);
            removed += count(original.getCc()) - count(cc);
            removed += count(original.getBcc()) - count(bcc);
            copy.setTo(to);
            copy.setCc(cc);
            copy.setBcc(bcc);
            if (decide(removed, count(to) + count(cc) + count(bcc))) {
                kept.add(copy);
            }
        }
        if (kept.size() == 1) {
            delegate.send(kept.get(0));
        } else if (!kept.isEmpty()) {
            delegate.send(kept.toArray(new SimpleMailMessage[0]));
        }
    }

    /** 메일 한 통에서 시스템 관리자 주소를 뺀다. 보낼 사람이 남으면 true. */
    private boolean keepNonAdmins(MimeMessage message, Set<Long> adminIds) {
        try {
            int removed = 0;
            int left = 0;
            for (RecipientType type : TYPES) {
                Address[] addresses = message.getRecipients(type);
                if (addresses == null) {
                    continue;
                }
                List<Address> keep = new ArrayList<>();
                for (Address address : addresses) {
                    String email = address instanceof InternetAddress internet ? internet.getAddress() : null;
                    if (isAdmin(email, adminIds)) {
                        removed++;
                    } else {
                        keep.add(address);
                    }
                }
                if (keep.size() != addresses.length) {
                    message.setRecipients(type, keep.isEmpty() ? null : keep.toArray(new Address[0]));
                }
                left += keep.size();
            }
            return decide(removed, left);
        } catch (MessagingException ex) {
            throw new MailParseException(ex);
        }
    }

    /** 뺀 수를 로그에 남기고, 남은 사람이 있으면 보낸다. */
    private static boolean decide(int removed, int left) {
        if (removed > 0) {
            if (left == 0) {
                log.info("[메일] 받는 사람이 시스템 관리자뿐이라 보내지 않았습니다({}명)", removed);
            } else {
                log.info("[메일] 시스템 관리자 {}명을 받는 사람에서 뺐습니다", removed);
            }
        }
        return left > 0;
    }

    private String[] withoutAdmins(String[] addresses, Set<Long> adminIds) {
        if (addresses == null) {
            return null;
        }
        return Arrays.stream(addresses).filter(a -> !isAdmin(parse(a), adminIds)).toArray(String[]::new);
    }

    /** "이름 <주소>" 형식도 주소만 꺼낸다. 풀 수 없으면 원문(직원으로 찾히지 않으면 그대로 둔다). */
    private static String parse(String address) {
        try {
            return new InternetAddress(address).getAddress();
        } catch (MessagingException ex) {
            return address;
        }
    }

    private static int count(String[] addresses) {
        return addresses == null ? 0 : addresses.length;
    }

    private boolean isAdmin(String email, Set<Long> adminIds) {
        if (email == null || adminIds.isEmpty()) {
            return false;
        }
        try {
            Optional<Long> id = employees.get().findByEmail(email).map(Employee::getId);
            return id.isPresent() && adminIds.contains(id.get());
        } catch (RuntimeException ex) {
            throw new MailPreparationException("받는 사람을 확인하지 못해 메일을 보내지 않았습니다.", ex);
        }
    }

    private Set<Long> adminIds() {
        try {
            return Set.copyOf(employees.get().findIdsByRole(Role.SYSTEM_ADMIN));
        } catch (RuntimeException ex) {
            throw new MailPreparationException("받는 사람을 확인하지 못해 메일을 보내지 않았습니다.", ex);
        }
    }
}
