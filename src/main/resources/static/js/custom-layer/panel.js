(() => {
    const panels = {
        map: document.getElementById("map-panel"),
        "custom-layer": document.getElementById("custom-layer-panel"),
        restaurant: document.getElementById("restaurant-panel"),
        accommodation: document.getElementById("accommodation-panel"),
        "agent-chat": document.getElementById("agent-chat-panel")
    };
    const customPanel = panels["custom-layer"];
    const tabs = [...document.querySelectorAll("[data-layer-tab]")];
    const latitude = document.getElementById("layer-latitude");
    const longitude = document.getElementById("layer-longitude");
    const feedback = document.getElementById("layer-feedback");
    let previewUrl = null;
    window.addEventListener("custom-layer:photo-reset", () => {
        if (previewUrl) URL.revokeObjectURL(previewUrl);
        previewUrl = null;
        const preview = document.getElementById("layer-photo-preview");
        preview.hidden = true;
        preview.removeAttribute("src");
    });

    // 모바일에서는 상단 메뉴가 가로 스크롤(스크롤바 숨김)이라 뒤쪽 메뉴(나만의 장소 지도·AI 분석)가 화면 밖에 있을 수 있다.
    // 선택된 메뉴가 보이도록 메뉴 줄만 가로로 옮긴다 (scrollIntoView는 페이지 세로 위치까지 움직여서 쓰지 않는다).
    function revealNavButton(button) {
        const nav = button.parentElement;
        if (!nav || nav.scrollWidth <= nav.clientWidth) return;
        const navBox = nav.getBoundingClientRect();
        const box = button.getBoundingClientRect();
        if (box.left < navBox.left) nav.scrollLeft -= navBox.left - box.left + 8;
        else if (box.right > navBox.right) nav.scrollLeft += box.right - navBox.right + 24;
    }

    function selectMenu(menu) {
        document.body.dataset.activeMenu = menu;
        Object.entries(panels).forEach(([key, panel]) => { if (panel) panel.hidden = key !== menu; });
        const results = document.getElementById("accommodation-results");
        if (results) results.hidden = menu !== "accommodation";
        document.querySelectorAll(".app-nav [data-menu]").forEach((button) => {
            button.setAttribute("aria-pressed", String(button.dataset.menu === menu));
            if (button.dataset.menu === menu) revealNavButton(button);
        });
        window.dispatchEvent(new CustomEvent("app:menu", { detail: { menu } }));
    }
    document.querySelectorAll("[data-menu]").forEach((button) => {
        button.addEventListener("click", () => selectMenu(button.dataset.menu));
    });
    function selectTab(selected) {
        tabs.forEach((tab) => {
            const active = tab === selected;
            tab.setAttribute("aria-selected", String(active));
            tab.tabIndex = active ? 0 : -1;
            document.getElementById(tab.dataset.layerTab).hidden = !active;
        });
        window.dispatchEvent(new CustomEvent("custom-layer:tab"));
    }
    tabs.forEach((tab, index) => {
        tab.addEventListener("click", () => selectTab(tab));
        tab.addEventListener("keydown", (event) => {
            if (!["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key)) return;
            event.preventDefault();
            const next = event.key === "Home" ? 0 : event.key === "End" ? tabs.length - 1
                : (index + (event.key === "ArrowRight" ? 1 : -1) + tabs.length) % tabs.length;
            selectTab(tabs[next]);
            tabs[next].focus();
        });
    });
    document.querySelectorAll(".month-options").forEach((select) => {
        if (select.id === "query-month") select.add(new Option("전체 월", ""));
        for (let month = 1; month <= 12; month++) select.add(new Option(`${month}월`, String(month)));
        select.value = select.id === "query-month" ? "" : String(new Date().getMonth() + 1);
    });
    function updatePosition() {
        if (latitude.value === "" || longitude.value === "") {
            feedback.textContent = "위도와 경도를 모두 입력하세요.";
            return;
        }
        if (!latitude.checkValidity() || !longitude.checkValidity()) {
            feedback.textContent = "위도는 -90~90, 경도는 -180~180 범위로 입력하세요.";
            return;
        }
        const position = { lat: Number(latitude.value), lng: Number(longitude.value) };
        feedback.textContent = "좌표를 전달했습니다. 그리기 도구에서 결과를 확인하세요.";
        window.dispatchEvent(new CustomEvent("custom-layer:position", { detail: position }));
    }
    window.addEventListener("custom-layer:map-click", (event) => {
        latitude.value = event.detail.lat.toFixed(6);
        longitude.value = event.detail.lng.toFixed(6);
        feedback.textContent = "클릭한 위치에 마커를 추가했습니다.";
    });
    document.getElementById("add-coordinate-marker").addEventListener("click", updatePosition);
    document.getElementById("layer-photo").addEventListener("change", (event) => {
        const preview = document.getElementById("layer-photo-preview");
        if (previewUrl) URL.revokeObjectURL(previewUrl);
        previewUrl = null;
        preview.hidden = true;
        preview.removeAttribute("src");
        const file = event.target.files[0];
        if (!file) return;
        if (!["image/jpeg", "image/png", "image/webp"].includes(file.type) || file.size > 5 * 1024 * 1024) {
            feedback.textContent = "5MB 이하의 JPG, PNG, WebP 사진을 선택하세요.";
            event.target.value = "";
            return;
        }
        previewUrl = URL.createObjectURL(file);
        preview.src = previewUrl;
        preview.hidden = false;
        feedback.textContent = "선택한 사진을 미리 보고 있어요.";
    });
    customPanel.querySelectorAll("form").forEach((form) => form.addEventListener("submit", (event) => event.preventDefault()));
    const requestedMenu = new URLSearchParams(location.search).get("menu");
    selectMenu(Object.hasOwn(panels, requestedMenu) ? requestedMenu : "accommodation");
})();