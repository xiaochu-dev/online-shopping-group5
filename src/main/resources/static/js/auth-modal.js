// 第 5 组商城 · 居中登录/注册弹窗交互
// 约束：不写 localStorage/sessionStorage，不记录密码/验证码，不改地址栏或浏览历史；
// 成功登录以服务端会话与重新取得的页面 HTML 为准，不用前端变量假造登录态。
(() => {
    'use strict';

    const PASSWORD_FIELD_NAMES = ['password', 'confirmPassword'];

    // ============ 密码显隐：弹窗与独立账号卡片共用（事件委托） ============
    function setPasswordVisible(button, input, visible) {
        if (!button || !input) return;
        input.type = visible ? 'text' : 'password';
        button.setAttribute('aria-pressed', String(visible));
        const isConfirm = input.name === 'confirmPassword' || (input.id || '').indexOf('confirm') >= 0;
        button.setAttribute('aria-label', (visible ? '隐藏' : '显示') + (isConfirm ? '确认密码' : '密码'));
        const use = button.querySelector('use');
        if (use) use.setAttribute('href', visible ? '#auth-ic-eye' : '#auth-ic-eye-off');
    }

    function resetPasswordToggles(root) {
        if (!root) return;
        root.querySelectorAll('[data-auth-toggle-password]').forEach(button => {
            const input = button.closest('.auth-field')?.querySelector('input');
            setPasswordVisible(button, input, false);
        });
    }

    document.addEventListener('click', event => {
        const target = event.target instanceof Element ? event.target.closest('[data-auth-toggle-password]') : null;
        if (!target) return;
        const field = target.closest('.auth-field');
        const input = field ? field.querySelector('input') : null;
        if (!input) return;
        event.preventDefault();
        setPasswordVisible(target, input, input.type === 'password');
    });

    const modal = document.getElementById('auth-modal');
    if (!modal) return;
    const panel = document.getElementById('auth-panel');
    if (!panel) return;

    const titleEl = document.getElementById('auth-title');
    const stateEl = document.getElementById('auth-state');
    const rolesEl = document.getElementById('auth-roles');
    const roleButtons = Array.from(modal.querySelectorAll('.auth-roles [data-auth-go]'));
    const inviteEl = document.getElementById('auth-invite');
    const returnEl = document.getElementById('auth-return');
    const feedbackEl = document.getElementById('auth-feedback');
    const forms = {
        buyer: modal.querySelector('[data-auth-form="buyer-login"]'),
        seller: modal.querySelector('[data-auth-form="seller-login"]'),
        phone: modal.querySelector('[data-auth-form="phone-login"]'),
        register: modal.querySelector('[data-auth-form="register"]')
    };
    const FORM_TO_VIEW = {
        'buyer-login': 'buyer',
        'seller-login': 'seller',
        'phone-login': 'phone',
        register: 'register'
    };
    const VIEW_LABELS = {
        buyer: '买家登录',
        seller: '卖家登录',
        phone: '验证码登录',
        register: '买家注册'
    };

    const state = {
        open: false,
        view: 'buyer',
        redirect: '',
        trigger: null,
        version: 0,
        controllers: new Set(),
        inerted: [],
        sendingCode: false
    };

    function focusElement(element) {
        if (!element || typeof element.focus !== 'function') return;
        try {
            element.focus({ preventScroll: true });
        } catch (error) {
            element.focus();
        }
    }

    function currentPageTarget() {
        return window.location.pathname + window.location.search;
    }

    function isSafeLocalTarget(target) {
        if (typeof target !== 'string' || target.length === 0) return false;
        if (target.charAt(0) !== '/' || target.charAt(1) === '/') return false;
        if (target.indexOf('\\') >= 0) return false;
        return !/[\u0000-\u001f]/.test(target);
    }

    function isGuest() {
        return !!document.querySelector('.store-bar--store .store-entry');
    }

    function hideFeedback() {
        if (!feedbackEl) return;
        feedbackEl.textContent = '';
        feedbackEl.hidden = true;
        feedbackEl.classList.remove('is-error');
        feedbackEl.setAttribute('role', 'status');
    }

    function showFeedback(message, kind) {
        if (!feedbackEl) return;
        feedbackEl.textContent = message || '';
        feedbackEl.hidden = !message;
        feedbackEl.classList.toggle('is-error', kind === 'error');
        feedbackEl.setAttribute('role', kind === 'error' ? 'alert' : 'status');
    }

    function setRedirect(value) {
        state.redirect = value;
        modal.querySelectorAll('input[name="redirect"]').forEach(input => {
            input.value = value;
        });
    }

    function clearFieldError(input) {
        if (!input) return;
        const helper = input.closest('.auth-group')?.querySelector('.auth-validation');
        if (helper) {
            helper.textContent = '';
            helper.hidden = true;
        }
        input.removeAttribute('aria-invalid');
        input.removeAttribute('aria-describedby');
    }

    function setFieldError(input, message) {
        if (!input) return;
        const helper = input.closest('.auth-group')?.querySelector('.auth-validation');
        if (!message) {
            clearFieldError(input);
            return;
        }
        if (helper) {
            helper.textContent = message;
            helper.hidden = false;
            if (!helper.id) helper.id = input.id + '-error';
            input.setAttribute('aria-describedby', helper.id);
        }
        input.setAttribute('aria-invalid', 'true');
    }

    function clearAllErrors(root) {
        if (!root) return;
        root.querySelectorAll('.auth-validation').forEach(helper => {
            helper.textContent = '';
            helper.hidden = true;
        });
        root.querySelectorAll('.auth-field input').forEach(input => {
            input.removeAttribute('aria-invalid');
            input.removeAttribute('aria-describedby');
        });
    }

    function clearPasswords(root) {
        if (!root) return;
        PASSWORD_FIELD_NAMES.forEach(name => {
            root.querySelectorAll('input[name="' + name + '"]').forEach(input => {
                input.value = '';
            });
        });
        resetPasswordToggles(root);
    }

    function clearSensitiveAndErrors() {
        clearPasswords(modal);
        modal.querySelectorAll('input[name="code"]').forEach(input => {
            input.value = '';
        });
        clearAllErrors(modal);
        hideFeedback();
    }

    function clearSensitiveForForm(form, type) {
        if (!form) return;
        if (type === 'phone-login') {
            const codeInput = form.querySelector('[data-auth-field="code"]');
            if (codeInput) codeInput.value = '';
            return;
        }
        clearPasswords(form);
    }

    function resetBusyState() {
        Object.values(forms).forEach(form => {
            if (!form) return;
            delete form.dataset.busy;
            form.removeAttribute('aria-busy');
            const submit = form.querySelector('button[type="submit"]');
            if (submit) submit.disabled = false;
        });
        const codeButton = modal.querySelector('[data-auth-send-code]');
        if (codeButton) {
            codeButton.disabled = false;
            codeButton.textContent = '获取验证码';
        }
        state.sendingCode = false;
    }

    function abortRequests() {
        state.controllers.forEach(controller => {
            try {
                controller.abort();
            } catch (error) {
                // 忽略已经结束的请求
            }
        });
        state.controllers.clear();
    }

    function beginRequest() {
        const controller = new AbortController();
        state.controllers.add(controller);
        return controller;
    }

    function isCurrent(version) {
        return state.open && !modal.hidden && state.version === version;
    }

    function lockBackground() {
        unlockBackground();
        state.inerted = [];
        Array.from(document.body.children).forEach(element => {
            if (element === modal) return;
            const tag = element.tagName;
            if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'LINK' || tag === 'NOSCRIPT') return;
            state.inerted.push({
                element,
                hadInert: element.hasAttribute('inert'),
                ariaHidden: element.getAttribute('aria-hidden')
            });
            element.setAttribute('inert', '');
            element.setAttribute('aria-hidden', 'true');
        });
        document.documentElement.classList.add('auth-modal-open');
    }

    function unlockBackground() {
        state.inerted.forEach(record => {
            if (!record.hadInert) record.element.removeAttribute('inert');
            if (record.ariaHidden === null) record.element.removeAttribute('aria-hidden');
            else record.element.setAttribute('aria-hidden', record.ariaHidden);
        });
        state.inerted = [];
        document.documentElement.classList.remove('auth-modal-open');
    }

    function showView(view, shouldFocus) {
        if (!forms[view]) view = 'buyer';
        state.view = view;
        panel.setAttribute('data-view', view);
        if (titleEl) titleEl.textContent = view === 'register' ? '买家注册' : '第5组商城';
        if (stateEl) stateEl.textContent = VIEW_LABELS[view];
        if (rolesEl) rolesEl.hidden = view === 'register';

        roleButtons.forEach(button => {
            const isSeller = view === 'seller';
            const pressed = button.getAttribute('data-auth-go') === (isSeller ? 'seller' : 'buyer');
            button.setAttribute('aria-pressed', String(pressed));
            const target = view === 'phone' && pressed ? forms.phone
                : (view === 'seller' && pressed ? forms.seller : forms.buyer);
            if (target) button.setAttribute('aria-controls', target.id);
        });

        if (inviteEl) inviteEl.hidden = view === 'seller' || view === 'register';
        if (returnEl) returnEl.hidden = view !== 'register';

        Object.keys(forms).forEach(key => {
            if (forms[key]) forms[key].hidden = key !== view;
        });

        setRedirect(view === 'seller' ? '/admin' : currentPageTarget());

        if (!shouldFocus) return;
        if (view === 'register') {
            focusElement(forms.register?.querySelector('[data-auth-field="username"]'));
        } else if (view === 'phone') {
            focusElement(forms.phone?.querySelector('[data-auth-field="code"]'));
        } else if (view === 'seller') {
            focusElement(forms.seller?.querySelector('[data-auth-field="username"]'));
        } else {
            focusElement(forms.buyer?.querySelector('[data-auth-field="username"]'));
        }
    }

    function openModal(view, trigger) {
        if (!forms[view]) view = 'buyer';
        state.trigger = trigger || document.activeElement;
        state.version += 1;
        abortRequests();
        resetBusyState();
        clearSensitiveAndErrors();
        state.open = true;
        modal.hidden = false;
        lockBackground();
        showView(view, true);
    }

    function switchView(view) {
        if (!forms[view] || view === state.view) return;
        state.version += 1;
        abortRequests();
        resetBusyState();
        clearSensitiveAndErrors();
        showView(view, true);
    }

    function closeModal(options) {
        const restoreFocus = !options || options.restoreFocus !== false;
        // 双重判定：即使状态与 DOM 意外不同步（如 hidden 属性已置位），点击关闭仍应把层收起
        if (!state.open && modal.hidden) return;
        const trigger = state.trigger;
        state.version += 1;
        abortRequests();
        resetBusyState();
        modal.hidden = true;
        state.open = false;
        unlockBackground();
        clearSensitiveAndErrors();
        state.trigger = null;
        if (restoreFocus && trigger && document.contains(trigger)) focusElement(trigger);
    }

    // ============ 校验与反馈 ============
    function validateForm(form) {
        const type = form.dataset.authForm;
        clearAllErrors(form);
        hideFeedback();
        let firstInvalid = null;
        const field = name => form.querySelector('[data-auth-field="' + name + '"]');
        const fail = (name, message) => {
            const input = field(name);
            if (!input) return;
            setFieldError(input, message);
            if (!firstInvalid) firstInvalid = input;
        };
        const trimmed = input => input ? input.value.trim() : '';

        if (type === 'buyer-login' || type === 'seller-login') {
            const username = field('username');
            const password = field('password');
            if (!trimmed(username)) fail('username', type === 'seller-login' ? '请输入卖家用户名' : '请输入买家用户名');
            if (!password || password.value.length === 0) fail('password', '请输入密码');
        } else if (type === 'phone-login') {
            const code = field('code');
            if (!/^[0-9]{6}$/.test(trimmed(code))) fail('code', '请输入 6 位数字验证码');
        } else if (type === 'register') {
            const username = field('username');
            const phone = field('phone');
            const password = field('password');
            const confirm = field('confirmPassword');
            const nameLength = trimmed(username).length;
            if (nameLength < 2 || nameLength > 20) fail('username', '用户名需为 2 至 20 个字符');
            const phoneValue = trimmed(phone);
            if (!phoneValue) fail('phone', '请填写联系电话');
            else if (phoneValue.length > 20) fail('phone', '联系电话不得超过 20 个字符');
            if (!password || password.value.length < 8) fail('password', '密码至少需要 8 个字符');
            if (!confirm || !confirm.value || confirm.value !== (password ? password.value : '')) {
                fail('confirmPassword', '请确认两次输入的密码一致');
            }
        }
        if (firstInvalid) {
            focusElement(firstInvalid);
            return false;
        }
        return true;
    }

    function readJson(response) {
        return response.text().then(text => {
            if (!text) return null;
            try {
                return JSON.parse(text);
            } catch (error) {
                return null;
            }
        });
    }

    function performRequest(url, options) {
        return fetch(url, options).then(response => readJson(response).then(data => ({ response, data })));
    }

    // ============ 验证码（直接复用原 JSON 端点，不重复发码） ============
    function sendCode(button) {
        const form = forms.phone;
        if (!form || state.sendingCode) return;
        const phoneInput = form.querySelector('input[name="phone"]');
        const phone = phoneInput ? phoneInput.value : '';
        if (!phone) {
            showFeedback('当前未配置专用测试号码，请使用账号密码登录', 'error');
            return;
        }
        const version = state.version;
        const controller = beginRequest();
        state.sendingCode = true;
        button.disabled = true;
        button.textContent = '发送中…';
        hideFeedback();

        const body = new URLSearchParams();
        body.set('phone', phone);
        body.set('redirect', state.redirect);

        performRequest(form.dataset.codeAction || '/buyer/login/phone/code', {
            method: 'POST',
            credentials: 'same-origin',
            headers: {
                'Accept': 'application/json',
                'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8'
            },
            body: body.toString(),
            signal: controller.signal
        }).then(({ data }) => {
            if (!isCurrent(version)) return;
            if (data && data.ok === true) {
                showFeedback(data.message || '验证码已生成', 'success');
                focusElement(form.querySelector('[data-auth-field="code"]'));
            } else {
                showFeedback((data && data.message) || '获取验证码失败，请稍后重试', 'error');
            }
        }).catch(error => {
            if (error && error.name === 'AbortError') return;
            if (!isCurrent(version)) return;
            showFeedback('网络异常，请检查网络后重试', 'error');
        }).finally(() => {
            state.controllers.delete(controller);
            if (isCurrent(version)) {
                state.sendingCode = false;
                button.disabled = false;
                button.textContent = '获取验证码';
            }
        });
    }

    // ============ 提交：显式弹窗请求头，按服务端明确结果判定 ============
    function submitForm(form) {
        const type = form.dataset.authForm;
        if (!type || form.dataset.busy === '1') return;
        if (!validateForm(form)) return;

        const version = state.version;
        const controller = beginRequest();
        const submitButton = form.querySelector('button[type="submit"]');
        form.dataset.busy = '1';
        form.setAttribute('aria-busy', 'true');
        if (submitButton) submitButton.disabled = true;

        const body = new URLSearchParams();
        Array.from(form.elements).forEach(element => {
            if (!element.name || element.disabled) return;
            if (element.type === 'checkbox' || element.type === 'radio') {
                if (element.checked) body.append(element.name, element.value);
            } else {
                body.append(element.name, element.value);
            }
        });

        performRequest(form.action, {
            method: 'POST',
            credentials: 'same-origin',
            headers: {
                'X-Auth-Modal': '1',
                'Accept': 'application/json',
                'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8'
            },
            body: body.toString(),
            signal: controller.signal
        }).then(({ data }) => {
            if (!isCurrent(version)) return;
            if (!data || typeof data !== 'object') {
                showFeedback('服务响应异常，请稍后重试', 'error');
                clearSensitiveForForm(form, type);
                return;
            }
            if (data.ok === true) {
                handleSuccess(form, type, data, version);
            } else {
                const message = typeof data.message === 'string' && data.message ? data.message : '操作失败，请稍后重试';
                showFeedback(message, 'error');
                clearSensitiveForForm(form, type);
                const focusTarget = type === 'phone-login'
                    ? form.querySelector('[data-auth-field="code"]')
                    : form.querySelector('[data-auth-field="password"]');
                focusElement(focusTarget);
            }
        }).catch(error => {
            if (error && error.name === 'AbortError') return;
            if (!isCurrent(version)) return;
            showFeedback('网络异常，请检查网络后重试', 'error');
            clearSensitiveForForm(form, type);
        }).finally(() => {
            state.controllers.delete(controller);
            if (isCurrent(version)) {
                delete form.dataset.busy;
                form.removeAttribute('aria-busy');
                if (submitButton) submitButton.disabled = false;
            }
        });
    }

    function handleSuccess(form, type, data, version) {
        if (type === 'register') {
            const message = typeof data.message === 'string' && data.message ? data.message : '注册成功，请使用新账号登录';
            const submittedName = form.querySelector('[data-auth-field="username"]');
            const username = typeof data.username === 'string' && data.username
                ? data.username
                : (submittedName ? submittedName.value.trim() : '');
            clearSensitiveAndErrors();
            showView('buyer', false);
            if (isSafeLocalTarget(data.redirect)) setRedirect(data.redirect);
            const buyerForm = forms.buyer;
            if (buyerForm) {
                const usernameInput = buyerForm.querySelector('[data-auth-field="username"]');
                if (usernameInput && username) usernameInput.value = username;
                const passwordInput = buyerForm.querySelector('[data-auth-field="password"]');
                if (passwordInput) passwordInput.value = '';
            }
            showFeedback(message, 'success');
            focusElement(buyerForm?.querySelector('[data-auth-field="password"]') || buyerForm?.querySelector('[data-auth-field="username"]'));
            return;
        }

        const target = data.redirect;
        if (!isSafeLocalTarget(target)) {
            showFeedback('服务响应异常，请稍后重试', 'error');
            clearSensitiveForForm(form, type);
            return;
        }

        if (type === 'seller-login') {
            closeModal({ restoreFocus: false });
            window.location.assign(target);
            return;
        }

        // 买家密码登录或验证码登录：关闭弹窗后按服务端会话刷新当前页（不重放任何 POST）。
        closeModal({ restoreFocus: false });
        if (target === currentPageTarget()) {
            refreshPageAfterBuyerLogin();
        } else {
            window.location.assign(target);
        }
    }

    // ============ 登录成功后按服务端 HTML 局部更新当前页，保留筛选、输入与滚动位置 ============
    function refreshPageAfterBuyerLogin() {
        const targetUrl = currentPageTarget();
        fetch(targetUrl, {
            method: 'GET',
            credentials: 'same-origin',
            cache: 'no-store',
            headers: { 'Accept': 'text/html' }
        }).then(response => {
            if (!response.ok) throw new Error('HTTP ' + response.status);
            return response.text();
        }).then(html => {
            const doc = new DOMParser().parseFromString(html, 'text/html');
            const oldBar = document.querySelector('.store-bar--store');
            const newBar = doc.querySelector('.store-bar--store');
            if (!oldBar || !newBar || newBar.querySelector('.store-entry')) {
                throw new Error('server session not reflected');
            }

            const oldSearch = oldBar.querySelector('.sf-search-input');
            const typedSearch = oldSearch ? oldSearch.value : null;
            const searchHadFocus = oldSearch && document.activeElement === oldSearch;
            oldBar.innerHTML = newBar.innerHTML;
            oldBar.className = newBar.className;
            const newSearch = oldBar.querySelector('.sf-search-input');
            if (newSearch && typedSearch !== null) newSearch.value = typedSearch;
            if (searchHadFocus && newSearch) focusElement(newSearch);

            // 首页/列表：按服务端数据更新收藏状态
            const oldCards = Array.from(document.querySelectorAll('.sf-card[data-product-id]'));
            doc.querySelectorAll('.sf-card[data-product-id]').forEach(newCard => {
                const id = newCard.getAttribute('data-product-id');
                const oldCard = oldCards.find(card => card.getAttribute('data-product-id') === id);
                if (!oldCard) return;
                const newFav = newCard.querySelector('.sf-fav');
                const oldFav = oldCard.querySelector('.sf-fav');
                if (newFav && oldFav) oldFav.replaceWith(document.importNode(newFav, true));
            });

            // 商品详情：用服务端已登录版本替换购买区与收藏操作
            const newBuy = doc.querySelector('.sf-buy-card');
            const oldBuy = document.querySelector('.sf-buy-card');
            if (newBuy && oldBuy) oldBuy.replaceWith(document.importNode(newBuy, true));
            const newDetailFav = doc.querySelector('.sf-detail-fav');
            const oldDetailFav = document.querySelector('.sf-detail-fav');
            if (newDetailFav && oldDetailFav) oldDetailFav.replaceWith(document.importNode(newDetailFav, true));
        }).catch(() => {
            // 任何局部更新失败都退回到真实服务端页面，避免显示过期登录态
            window.location.reload();
        });
    }

    // ============ 事件绑定（弹窗内部、入口、游客拦截、键盘） ============
    modal.addEventListener('click', event => {
        if (event.target === modal) {
            event.preventDefault();
            closeModal();
            return;
        }
        const target = event.target instanceof Element ? event.target.closest('button') : null;
        if (!target || target.disabled) return;
        if (target.hasAttribute('data-auth-action') && target.getAttribute('data-auth-action') === 'dismiss') {
            event.preventDefault();
            closeModal();
            return;
        }
        if (target.hasAttribute('data-auth-send-code')) {
            event.preventDefault();
            sendCode(target);
            return;
        }
        if (target.hasAttribute('data-auth-go')) {
            const view = target.getAttribute('data-auth-go');
            if (forms[view] && view !== state.view) {
                event.preventDefault();
                switchView(view);
            }
        }
    });

    modal.addEventListener('submit', event => {
        const form = event.target instanceof Element ? event.target.closest('form[data-auth-form]') : null;
        if (!form) return;
        event.preventDefault();
        submitForm(form);
    });

    modal.addEventListener('input', event => {
        const target = event.target;
        if (!(target instanceof Element) || !target.matches('[data-auth-field]')) return;
        clearFieldError(target);
        if (target.dataset.authField === 'password') {
            const form = target.closest('form[data-auth-form]');
            if (form && form.dataset.authForm === 'register') {
                const confirm = form.querySelector('[data-auth-field="confirmPassword"]');
                if (confirm) clearFieldError(confirm);
            }
        }
    });

    document.addEventListener('click', event => {
        if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
        if (!(event.target instanceof Element)) return;
        const sellerLink = event.target.closest('.sf-seller-login');
        if (sellerLink) {
            event.preventDefault();
            openModal('seller', sellerLink);
            return;
        }
        const detailLogin = event.target.closest('.sf-login-buy a');
        if (detailLogin) {
            event.preventDefault();
            openModal('buyer', detailLogin);
            return;
        }
        const entry = event.target.closest('.store-bar--store .store-entry');
        if (entry) {
            event.preventDefault();
            openModal('buyer', entry);
        }
    });

    // 游客收藏/加购/详情收藏：拦截提交，只打开弹窗，不写入也不在登录后自动重放
    document.addEventListener('submit', event => {
        const form = event.target;
        if (!form || form.tagName !== 'FORM' || !form.matches) return;
        if (!isGuest()) return;
        if (!form.matches('.sf-fav, .sf-add, .sf-detail-fav form')) return;
        event.preventDefault();
        event.stopImmediatePropagation();
        openModal('buyer', form.querySelector('button[type="submit"]') || form);
    }, true);

    function getFocusableElements() {
        return Array.from(panel.querySelectorAll('button, input, a[href], [tabindex]:not([tabindex="-1"])'))
            .filter(element => !element.disabled && element.tabIndex >= 0 && !element.closest('[hidden]')
                && !(element.tagName === 'INPUT' && element.type === 'hidden'));
    }

    document.addEventListener('keydown', event => {
        if (!state.open || modal.hidden) return;
        if (event.key === 'Escape' || event.key === 'Esc') {
            event.preventDefault();
            event.stopPropagation();
            closeModal();
            return;
        }
        if (event.key !== 'Tab') return;
        const focusable = getFocusableElements();
        if (!focusable.length) {
            event.preventDefault();
            focusElement(panel);
            return;
        }
        const first = focusable[0];
        const last = focusable[focusable.length - 1];
        const active = document.activeElement;
        if (!panel.contains(active)) {
            event.preventDefault();
            focusElement(event.shiftKey ? last : first);
            return;
        }
        if (event.shiftKey && active === first) {
            event.preventDefault();
            focusElement(last);
        } else if (!event.shiftKey && active === last) {
            event.preventDefault();
            focusElement(first);
        }
    }, true);
})();
