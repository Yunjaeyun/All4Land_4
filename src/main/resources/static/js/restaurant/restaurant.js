const SAFETY_LABELS = ["매우 안전", "안전", "보통", "주의", "위험"];

async function initRestaurants(map) {
    const toggle = document.getElementById("layer-restaurant");
    const addButton = document.getElementById("restaurant-add");
    const hint = document.getElementById("restaurant-hint");
    const form = document.getElementById("restaurant-form");
    const coords = document.getElementById("restaurant-coords");
    const submitButton = document.getElementById("restaurant-submit");
    const message = document.getElementById("restaurant-message");
    const list = document.getElementById("restaurant-list");
    const count = document.getElementById("restaurant-count");
    const empty = document.getElementById("restaurant-empty");
    const scopeBox = document.querySelector(".restaurant-scope");
    const allButton = document.getElementById("restaurant-scope-all");
    const mineButton = document.getElementById("restaurant-scope-mine");
    const scopeHint = document.getElementById("restaurant-scope-hint");
    const infoWindow = new google.maps.InfoWindow();
    const entries = new Map();
    let openEntry = null;
    let picking = false;
    let picked = null;
    let draftMarker = null;
    let scope = "all";
    let loadRevision = 0;

    const loggedIn = scopeBox.dataset.loggedIn === "true";
    mineButton.disabled = !loggedIn;
    scopeHint.hidden = loggedIn;

    const baseStyles = map.get("styles") || [];
    const restaurantStyles = [...baseStyles, { featureType: "poi.business", stylers: [{ visibility: "on" }] }];
    function syncMapStyles() {
        map.setOptions({ styles: document.body.dataset.activeMenu === "restaurant" ? restaurantStyles : baseStyles });
    }
    syncMapStyles();

    function showMessage(text, isError = false) {
        message.textContent = text;
        message.classList.toggle("error", isError);
        message.hidden = false;
    }

    function failureText(response, body, fallback) {
        if (body.message) return body.message;
        if (response.status === 401) return "로그인하면 맛집을 등록하고 관리할 수 있어요.";
        return fallback;
    }

    function photoElement(url, className) {
        const img = document.createElement("img");
        img.className = className;
        img.src = url;
        img.alt = "";
        img.loading = "lazy";
        return img;
    }

    function routeUrl(restaurant) {
        return `https://www.google.com/maps/dir/?api=1&destination=${restaurant.latitude},${restaurant.longitude}`;
    }

    function starText(rating) {
        if (rating == null) return "";
        const full = Math.max(0, Math.min(5, Math.round(Number(rating))));
        return "★".repeat(full) + "☆".repeat(5 - full);
    }

    function ratingText(rating) {
        return rating == null ? "" : Number(rating).toFixed(1);
    }


    function infoContent(entry) {
        const { restaurant } = entry;
        const box = document.createElement("article");
        box.className = "restaurant-info";

        const band = document.createElement("div");
        band.className = `ri-band level-${restaurant.safetyLevel}`;
        band.textContent = `치안 ${restaurant.safetyLevel}등급 · ${SAFETY_LABELS[restaurant.safetyLevel - 1]}`;

        const body = document.createElement("div");
        body.className = "ri-body";

        const kicker = document.createElement("p");
        kicker.className = "ri-kicker";
        kicker.textContent = restaurant.cuisineType || "맛집";

        const title = document.createElement("h3");
        title.className = "ri-title";
        title.textContent = restaurant.name;

        body.append(kicker, title);

        if (restaurant.rating != null) {
            const rating = document.createElement("p");
            rating.className = "ri-rating";
            rating.textContent = `${starText(restaurant.rating)} ${ratingText(restaurant.rating)}`;
            body.append(rating);
        }

        if (restaurant.address) {
            const address = document.createElement("p");
            address.className = "ri-address";
            address.textContent = restaurant.address;
            body.append(address);
        }

        const author = document.createElement("div");
        author.className = "ri-author";
        author.textContent = restaurant.authorNickname ? `작성자 ${restaurant.authorNickname}` : "작성자 정보 없음";
        body.append(author);

        if (restaurant.lsoaName) {
            const area = document.createElement("p");
            area.className = "ri-area";
            area.textContent = restaurant.lsoaName;
            body.append(area);
        }

        const route = document.createElement("a");
        route.className = "ri-route";
        route.href = routeUrl(restaurant);
        route.target = "_blank";
        route.rel = "noopener noreferrer";
        route.textContent = "길찾기";

        box.append(band, body, route);
        if (restaurant.mine) {
            const deleteButton = document.createElement("button");
            deleteButton.type = "button";
            deleteButton.className = "ri-delete";
            deleteButton.textContent = "맛집 삭제";
            deleteButton.addEventListener("click", () => deleteRestaurant(entry, deleteButton));
            box.append(deleteButton);
        }
        if (restaurant.photoUrl) {
            box.prepend(photoElement(restaurant.photoUrl, "ri-photo"));
        }
        return box;
    }

    function detailText(restaurant) {
        return [restaurant.cuisineType, restaurant.rating != null ? `★ ${restaurant.rating}` : null]
            .filter(Boolean).join(" · ");
    }

    function syncListState() {
        count.textContent = entries.size;
        empty.hidden = entries.size > 0;
    }

    function showMarkers() {
        toggle.checked = true;
        entries.forEach(({ marker }) => marker.setMap(map));
    }

    function openInfo(entry) {
        infoWindow.setContent(infoContent(entry));
        infoWindow.open({ map, anchor: entry.marker });
        openEntry = entry;
    }

    function listItem(entry) {
        const { restaurant } = entry;
        const item = document.createElement("li");
        item.className = "restaurant-card";
        const focusButton = document.createElement("button");
        focusButton.type = "button";
        focusButton.className = "restaurant-item";

        const top = document.createElement("span");
        top.className = "rc-top";
        const kicker = document.createElement("span");
        kicker.className = "rc-kicker";
        kicker.textContent = restaurant.cuisineType || "맛집";
        const stars = document.createElement("span");
        stars.className = "rc-stars";
        stars.textContent = restaurant.rating != null ? `${starText(restaurant.rating)} ${ratingText(restaurant.rating)}` : "평점 없음";
        top.append(kicker, stars);

        const name = document.createElement("strong");
        name.className = "rc-title";
        name.textContent = restaurant.name;

        const address = document.createElement("span");
        address.className = "rc-address";
        address.textContent = restaurant.address || "";

        const meta = document.createElement("span");
        meta.className = "rc-meta";
        const author = document.createElement("span");
        author.className = "rc-author";
        author.textContent = restaurant.authorNickname ? `작성자 ${restaurant.authorNickname}` : "작성자 정보 없음";
        const safety = document.createElement("span");
        safety.className = `rc-safety level-${restaurant.safetyLevel}`;
        safety.textContent = `치안 ${restaurant.safetyLevel}등급`;
        meta.append(author, safety);

        focusButton.append(top, name, address, meta);
        if (restaurant.photoUrl) {
            focusButton.prepend(photoElement(restaurant.photoUrl, "rc-photo"));
        }
        focusButton.addEventListener("click", () => {
            showMarkers();
            map.panTo(entry.marker.getPosition());
            if (map.getZoom() < 15) map.setZoom(15);
            openInfo(entry);
        });

        item.append(focusButton);
        return item;
    }

    function removeEntry(id) {
        const entry = entries.get(id);
        if (!entry) return;
        if (openEntry === entry) infoWindow.close();
        entry.marker.setMap(null);
        entry.item.remove();
        entries.delete(id);
        syncListState();
    }

    function clearEntries() {
        infoWindow.close();
        openEntry = null;
        entries.forEach(({ marker, item }) => {
            marker.setMap(null);
            item.remove();
        });
        entries.clear();
        syncListState();
    }

    function askConfirm({ title, description, confirmLabel }) {
        return new Promise((resolve) => {
            const overlay = document.createElement("div");
            overlay.className = "rm-overlay";
            const dialog = document.createElement("div");
            dialog.className = "rm-dialog";
            dialog.setAttribute("role", "alertdialog");
            dialog.setAttribute("aria-modal", "true");
            dialog.setAttribute("aria-labelledby", "rm-title");
            dialog.setAttribute("aria-describedby", "rm-desc");

            const icon = document.createElement("span");
            icon.className = "rm-icon";
            icon.setAttribute("aria-hidden", "true");
            icon.innerHTML = '<svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 9v4"/><path d="M12 17h.01"/><path d="M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z"/></svg>';

            const heading = document.createElement("p");
            heading.id = "rm-title";
            heading.className = "rm-title";
            heading.textContent = title;

            const desc = document.createElement("p");
            desc.id = "rm-desc";
            desc.className = "rm-desc";
            desc.textContent = description;

            const actions = document.createElement("div");
            actions.className = "rm-actions";
            const cancel = document.createElement("button");
            cancel.type = "button";
            cancel.className = "rm-btn";
            cancel.textContent = "취소";
            const ok = document.createElement("button");
            ok.type = "button";
            ok.className = "rm-btn danger";
            ok.textContent = confirmLabel;

            const close = (result) => {
                document.removeEventListener("keydown", onKey);
                overlay.remove();
                resolve(result);
            };
            const onKey = (event) => {
                if (event.key === "Escape") close(false);
            };
            cancel.addEventListener("click", () => close(false));
            ok.addEventListener("click", () => close(true));
            overlay.addEventListener("click", (event) => {
                if (event.target === overlay) close(false);
            });
            document.addEventListener("keydown", onKey);

            actions.append(cancel, ok);
            dialog.append(icon, heading, desc, actions);
            overlay.append(dialog);
            document.body.append(overlay);
            cancel.focus();
        });
    }

    async function uploadPhoto(id, file) {
        const payload = new FormData();
        payload.append("photo", file);
        try {
            const response = await fetch(`/api/restaurants/${id}/photo`, {
                method: "POST",
                headers: csrfHeaders(),
                body: payload
            });
            if (!response.ok) return null;
            return await response.json();
        } catch (error) {
            return null;
        }
    }

    async function deleteRestaurant(entry, button) {
        const { restaurant } = entry;
        const ok = await askConfirm({
            title: "맛집을 삭제할까요?",
            description: `'${restaurant.name}'을(를) 삭제하면 다른 사람들도 이 맛집을 볼 수 없어요. 삭제한 뒤에는 되돌릴 수 없어요.`,
            confirmLabel: "삭제하기"
        });
        if (!ok) return;
        button.disabled = true;
        try {
            const response = await fetch(`/api/restaurants/${restaurant.id}`, {
                method: "DELETE",
                headers: csrfHeaders()
            });
            if (response.status === 403) {
                showMessage("본인이 등록한 맛집만 삭제할 수 있어요.", true);
                return;
            }
            if (!response.ok && response.status !== 404) {
                const body = await response.json().catch(() => ({}));
                showMessage(failureText(response, body, `삭제에 실패했습니다. (HTTP ${response.status})`), true);
                return;
            }
            removeEntry(restaurant.id);
            showMessage(`'${restaurant.name}'을(를) 삭제했습니다.`);
        } catch (error) {
            showMessage("서버에 연결할 수 없습니다.", true);
        } finally {
            button.disabled = false;
        }
    }

    function addRestaurant(restaurant, { prepend = false } = {}) {
        const marker = new google.maps.Marker({
            position: { lat: Number(restaurant.latitude), lng: Number(restaurant.longitude) },
            map: toggle.checked ? map : null,
            title: restaurant.name,
            zIndex: 10,
            icon: {
                url: "data:image/svg+xml," + encodeURIComponent("<svg xmlns='http://www.w3.org/2000/svg' width='32' height='40' viewBox='0 0 32 40'><path d='M16 1.5C8.3 1.5 2 7.8 2 15.5 2 25.5 16 38.5 16 38.5S30 25.5 30 15.5C30 7.8 23.7 1.5 16 1.5Z' fill='#c27a3a' stroke='#ffffff' stroke-width='2.2'/><g transform='translate(16 15) scale(0.5) translate(-12 -12)' fill='none' stroke='#ffffff' stroke-width='3' stroke-linecap='round' stroke-linejoin='round'><path d='M3 2v7c0 1.1.9 2 2 2h4a2 2 0 0 0 2-2V2'/><path d='M7 2v20'/><path d='M21 15V2a5 5 0 0 0-5 5v6c0 1.1.9 2 2 2h3Zm0 0v7'/></g></svg>"),
                scaledSize: new google.maps.Size(32, 40),
                anchor: new google.maps.Point(16, 40)
            }
        });
        const entry = { restaurant, marker };
        entry.item = listItem(entry);
        marker.addListener("click", () => openInfo(entry));
        entries.set(restaurant.id, entry);
        if (prepend) list.prepend(entry.item);
        else list.append(entry.item);
        syncListState();
    }

    function resetAdding() {
        picking = false;
        picked = null;
        hint.hidden = true;
        form.hidden = true;
        form.reset();
        syncPhotoPreview();
        addButton.disabled = !loggedIn;
        map.setOptions({ draggableCursor: null });
        if (draftMarker) draftMarker.setMap(null);
        draftMarker = null;
    }

    async function loadRestaurants(nextScope) {
        const revision = ++loadRevision;
        scope = nextScope;
        clearEntries();
        let restaurants;
        try {
            const response = await fetch(`/api/restaurants?scope=${nextScope}`, {
                headers: { Accept: "application/json" }
            });
            const contentType = response.headers.get("content-type") || "";
            if (!response.ok || !contentType.includes("application/json")) {
                const text = await response.text();
                console.error("[맛집] 목록 응답 오류", response.status, contentType, text.slice(0, 300));
                throw new Error(`HTTP ${response.status}`);
            }
            restaurants = await response.json();
        } catch (error) {
            console.error("[맛집] 목록 불러오기 실패", error);
            if (revision !== loadRevision) return;
            showMessage("맛집 목록을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.", true);
            return;
        }
        if (revision !== loadRevision) return;
        try {
            restaurants.forEach((restaurant) => addRestaurant(restaurant));
            syncListState();
        } catch (error) {
            console.error("[맛집] 목록 표시 실패", error);
            showMessage("맛집을 표시하는 중 문제가 생겼어요. 페이지를 새로고침해 주세요.", true);
        }
    }

    function setScope(nextScope) {
        if (nextScope === scope) return;
        allButton.setAttribute("aria-pressed", String(nextScope === "all"));
        mineButton.setAttribute("aria-pressed", String(nextScope === "mine"));
        allButton.className = nextScope === "all" ? "button" : "button secondary";
        mineButton.className = nextScope === "mine" ? "button" : "button secondary";
        message.hidden = true;
        loadRestaurants(nextScope);
    }

    allButton.addEventListener("click", () => setScope("all"));
    mineButton.addEventListener("click", () => setScope("mine"));

    toggle.addEventListener("change", () => {
        entries.forEach(({ marker }) => marker.setMap(toggle.checked ? map : null));
        if (!toggle.checked) infoWindow.close();
    });

    addButton.addEventListener("click", () => {
        picking = true;
        addButton.disabled = true;
        hint.hidden = false;
        message.hidden = true;
        map.setOptions({ draggableCursor: "crosshair" });
    });
    document.getElementById("restaurant-pick-cancel").addEventListener("click", resetAdding);
    document.getElementById("restaurant-form-cancel").addEventListener("click", resetAdding);

    window.addEventListener("app:menu", (event) => {
        if (event.detail.menu !== "restaurant" && (picking || !form.hidden)) resetAdding();
        if (event.detail.menu !== "restaurant") infoWindow.close();
        syncMapStyles();
    });

    map.addListener("click", (event) => {
        if (document.body.dataset.activeMenu !== "restaurant") return;
        if (!picking && form.hidden) return;
        if (event.placeId) event.stop();
        picking = false;
        picked = event.latLng;
        hint.hidden = true;
        form.hidden = false;
        map.setOptions({ draggableCursor: null });
        coords.textContent = `위치 ${picked.lat().toFixed(6)}, ${picked.lng().toFixed(6)} · 지도를 다시 클릭하면 위치가 바뀝니다`;
        if (!draftMarker) draftMarker = new google.maps.Marker({ map, zIndex: 20 });
        draftMarker.setPosition(picked);
        form.elements.name.focus();
    });

    const photoInput = form.elements.photo;
    const photoPreview = document.getElementById("restaurant-photo-preview");
    const photoLabel = document.getElementById("restaurant-photo-label");
    const photoClear = document.getElementById("restaurant-photo-clear");

    function syncPhotoPreview() {
        const file = photoInput.files[0];
        if (photoPreview.src.startsWith("blob:")) URL.revokeObjectURL(photoPreview.src);
        photoPreview.removeAttribute("src");
        photoPreview.hidden = !file;
        photoClear.hidden = !file;
        photoLabel.textContent = file ? "사진 바꾸기" : "사진 등록하기";
        if (file) photoPreview.src = URL.createObjectURL(file);
    }

    photoInput.addEventListener("change", syncPhotoPreview);
    photoClear.addEventListener("click", () => {
        photoInput.value = "";
        syncPhotoPreview();
    });

    form.addEventListener("submit", async (event) => {
        event.preventDefault();
        const data = new FormData(form);
        const rating = data.get("rating");
        submitButton.disabled = true;
        try {
            const response = await fetch("/api/restaurants", {
                method: "POST",
                headers: { "Content-Type": "application/json", ...csrfHeaders() },
                body: JSON.stringify({
                    name: data.get("name"),
                    address: data.get("address"),
                    cuisineType: data.get("cuisineType") || null,
                    rating: rating === "" ? null : Number(rating),
                    latitude: picked.lat(),
                    longitude: picked.lng()
                })
            });
            const body = await response.json().catch(() => ({}));
            if (!response.ok) {
                showMessage(failureText(response, body, `저장에 실패했습니다. (HTTP ${response.status})`), true);
                return;
            }
            let saved = body;
            let photoFailed = false;
            const photo = data.get("photo");
            if (photo && photo.size > 0) {
                const uploaded = await uploadPhoto(body.id, photo);
                if (uploaded) saved = uploaded;
                else photoFailed = true;
            }
            showMarkers();
            addRestaurant(saved, { prepend: true });
            resetAdding();
            if (photoFailed) {
                showMessage("맛집은 등록했지만 사진은 올라가지 않았어요. 파일 크기(5MB 이하)와 형식(jpg, png, webp)을 확인해 주세요.", true);
            } else {
                showMessage(`'${saved.name}'을(를) 등록했습니다.`);
            }
        } catch (error) {
            showMessage("서버에 연결할 수 없습니다.", true);
        } finally {
            submitButton.disabled = false;
        }
    });

    await loadRestaurants("all");
    toggle.disabled = false;
    addButton.disabled = !loggedIn;
    addButton.title = loggedIn ? "" : "로그인하면 맛집을 등록할 수 있어요.";
}