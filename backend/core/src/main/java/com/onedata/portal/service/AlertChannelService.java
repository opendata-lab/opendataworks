package com.onedata.portal.service;

import cn.hutool.crypto.digest.DigestUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.*;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.portal.AlertChannelModels.*;
import com.onedata.portal.entity.AlertChannel;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.AlertChannelMapper;
import com.onedata.portal.service.AlertSender.Target;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import java.net.URI;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static org.springframework.util.StringUtils.hasText;

@Service
@RequiredArgsConstructor
public class AlertChannelService {
    private final AlertChannelMapper channels;
    private final SpaceAccessService spaces;
    private final PermissionCredentialCipher cipher;
    private final ObjectMapper json;
    private final AlertSender sender;

    static void requireAdmin() {
        var p = PrincipalContextHolder.getContext();
        if (p == null || !p.isAdmin() || p.getAuthenticationMethod() != CurrentPrincipal.AuthenticationMethod.SESSION)
            throw new ForbiddenException("仅平台管理员可管理告警通道");
    }

    public List<Channel> list(String name, String type, Boolean enabled, boolean failed) {
        requireAdmin();
        return channels.selectList(Wrappers.<AlertChannel>query().like(hasText(name), "name", name)
                .eq(hasText(type), "type", type).eq(enabled != null, "enabled", enabled).orderByDesc("id"))
                .stream().map(this::view)
                .filter(c -> !failed || c.last() != null && "FAILED".equals(c.last().status())).toList();
    }

    private AlertChannel get(Long id) {
        AlertChannel row = channels.selectById(id);
        if (row == null) throw new BusinessException("告警通道不存在");
        return row;
    }

    private AlertChannel lock(long id) {
        AlertChannel row = channels.lock(id);
        if (row == null) throw new BusinessException("告警通道不存在");
        return row;
    }

    boolean authorized(AlertChannel row, long scope) {
        if (row == null) return false;
        if (scope == 0 || row.getAllSpaces()) return true;
        try { return List.of(json.readValue(row.getSpaceIds(), Long[].class)).contains(scope); }
        catch (JsonProcessingException ex) { return false; }
    }

    Receipt send(AlertChannel row, com.onedata.portal.dto.portal.AlertModels.Message message) {
        try {
            var target = json.readValue(cipher.decrypt(row.getTargetCipher()), Target.class);
            return sender.send(target, message.event(), message.card());
        } catch (Exception ex) { return new Receipt(false, null, null, 0, "请检查通道凭据和接收地址"); }
    }

    private Channel view(AlertChannel row) {
        try {
            var since = java.time.LocalDateTime.now().minusDays(7);
            return new Channel(row.getId(), row.getName(), row.getType(), row.getEnabled(), row.getAllSpaces(),
                    List.of(json.readValue(row.getSpaceIds(), Long[].class)), true,
                    row.getSecretConfigured(), row.getHeadersConfigured(), channels.references(row.getId()).size(),
                    channels.last(row.getId()), channels.countSent(row.getId(), since, false),
                    channels.countSent(row.getId(), since, true));
        } catch (JsonProcessingException e) { throw new BusinessException("无法读取通道可用空间"); }
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Channel save(Long id, Draft draft) {
        requireAdmin();
        if (draft.id() != null && !draft.id().equals(id)) throw new BusinessException("通道 ID 不一致");
        AlertChannel row = id == null ? new AlertChannel() : lock(id);
        Channel before = id == null ? null : view(row);
        String name = draft.name() == null ? row.getName() : draft.name().trim();
        if (!hasText(name) || name.length() > 128) throw new BusinessException("通道名称须为 1 至 128 个字符");
        row.setName(name);
        row.setEnabled(draft.enabled() != null ? draft.enabled() : before == null || before.enabled());
        if (row.getEnabled()) sender.portalUrl();
        if (before == null || draft.allSpaces() != null || draft.spaceIds() != null) {
            boolean all = draft.allSpaces() != null ? draft.allSpaces() : draft.spaceIds() == null;
            List<Long> ids = all || draft.spaceIds() == null ? List.of() : draft.spaceIds().stream().distinct().toList();
            if (!all && (ids.isEmpty() || !spaces.manageable().stream().map(SpaceAccessService.Manageable::id)
                    .toList().containsAll(ids))) throw new BusinessException("请选择有效的可用空间");
            if (id != null && !all) {
                var blocked = channels.references(id).stream().filter(r -> r.scopeId() != 0 && !ids.contains(r.scopeId()))
                        .map(r -> r.spaceName() + " · " + r.ruleName()).toList();
                if (!blocked.isEmpty()) throw new BusinessException("通道仍被引用：" + String.join("、", blocked));
            }
            row.setAllSpaces(all);
            row.setSpaceIds(ids.toString());
        }
        // 允许在目标无法解析或旧密钥不可用时停用通道。
        if (before == null || hasText(draft.url()) || hasText(draft.secret()) || draft.headers() != null
                || (draft.type() != null && !draft.type().equals(row.getType()))) {
            Target target = resolve(draft, before == null ? null : row);
            sender.validate(target);
            row.setType(target.type());
            row.setTargetFingerprint(fingerprint(target.url()));
            row.setSecretConfigured(target.secret() != null);
            row.setHeadersConfigured(!target.headers().isEmpty());
            try {
                row.setTargetCipher(cipher.encrypt(json.writeValueAsString(target)));
            } catch (JsonProcessingException e) { throw new BusinessException("无法保存通道凭据"); }
        }
        try {
            if (id == null) channels.insert(row);
            else if (channels.updateById(row) == 0) throw new BusinessException("告警通道不存在");
        } catch (DuplicateKeyException e) { throw new BusinessException("该接收地址已登记"); }
        audit(row, before);
        return view(row);
    }

    private static String fingerprint(String url) {
        URI u = URI.create(url).normalize();
        String path = u.getRawPath().isEmpty() ? "/" : u.getRawPath();
        return DigestUtil.sha256Hex(u.getHost().toLowerCase(Locale.ROOT) + ":" + (u.getPort() < 0 ? 443 : u.getPort())
                + path + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery()));
    }

    private Target resolve(Draft draft, AlertChannel row) {
        Target old = null;
        if (row != null) {
            try {
                old = json.readValue(cipher.decrypt(row.getTargetCipher()), Target.class);
            } catch (JsonProcessingException e) { throw new BusinessException("无法读取通道凭据"); }
        }
        String type = draft.type() == null && old != null ? old.type() : draft.type();
        String url = hasText(draft.url()) ? draft.url().trim() : null;
        String secret = hasText(draft.secret()) ? draft.secret() : null;
        var headers = draft.headers();
        if (old != null) {
            if (url == null && !old.type().equals(type)) throw new BusinessException("切换类型请重新填写接收地址");
            if (url == null) url = old.url();
            if (url.equals(old.url()) && old.type().equals(type)) {
                if (secret == null) secret = old.secret();
                if (headers == null || headers.isEmpty()) headers = old.headers();
            } else if ((old.secret() != null && secret == null) || ("WEBHOOK".equals(type)
                    && !old.headers().isEmpty() && (headers == null || headers.isEmpty()))) {
                throw new BusinessException("更换目标请重新填写签名密钥和所需请求头");
            }
        }
        if (url == null) throw new BusinessException("请填写接收地址");
        return new Target(type, url, secret, headers == null ? Map.of() : headers);
    }

    public Receipt test(Draft draft) {
        requireAdmin();
        try {
            return sender.test(resolve(draft, draft.id() == null ? null : get(draft.id())));
        } catch (BusinessException e) { return new Receipt(false, null, null, 0, e.getMessage()); }
    }

    public List<Reference> references(Long id) {
        requireAdmin();
        get(id);
        return channels.references(id);
    }

    @Transactional
    public List<Reference> delete(Long id) {
        requireAdmin();
        AlertChannel row = lock(id);
        var refs = channels.references(id);
        if (!refs.isEmpty()) return refs;
        if (channels.deleteById(id) == 0) throw new BusinessException("告警通道不存在");
        audit(row, null);
        return List.of();
    }

    private static void audit(AlertChannel row, Channel before) {
        var h = OperationAuditContext.active();
        if (h == null) return;
        h.object("ALERT_CHANNEL", row.getId().toString(), row.getName())
                .putSummary("type", row.getType()).putSummary("enabled", row.getEnabled())
                .putSummary("spaces", row.getAllSpaces() ? "ALL" : row.getSpaceIds());
        if (before != null && before.enabled() != row.getEnabled())
            h.action(row.getEnabled() ? "ALERT_CHANNEL_ENABLE" : "ALERT_CHANNEL_DISABLE")
                    .addChange("enabled", Boolean.toString(before.enabled()), row.getEnabled().toString());
    }
}
