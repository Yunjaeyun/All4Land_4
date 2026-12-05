/* GeoAgent 답변의 lsoa_codes·boroughs를 지도에 강조한다.
 * 주제도(map.data)는 건드리지 않고 별도 google.maps.Data 레이어에 강조할 구역만 다시 그린다.
 * 그래서 주제 색·자치구 마우스오버(revertStyle)와 서로 덮어쓰지 않는다. */
(() => {
    const LSOA_STYLE = { fillColor: "#5b3cc4", fillOpacity: 0.55, strokeColor: "#2e1d7a", strokeOpacity: 1, strokeWeight: 1.5, zIndex: 3, clickable: false };
    const BOROUGH_STYLE = { fillColor: "#5b3cc4", fillOpacity: 0.16, strokeColor: "#5b3cc4", strokeOpacity: 0.35, strokeWeight: 0.5, zIndex: 2, clickable: false };

    /**
     * GeoJSON feature 목록에서 강조할 것을 고른다 (순수 함수, 테스트 대상).
     * - LSOA: properties.code가 lsoaCodes에 있는 것 (대소문자 무시)
     * - 자치구: properties.borough가 boroughs에 있는 것. 이미 LSOA로 고른 feature는 다시 넣지 않는다
     * 반환: { lsoa: [feature], borough: [feature], missingCodes: [코드] }
     */
    function pickFeatures(features, lsoaCodes = [], boroughs = []) {
        const codes = new Set((lsoaCodes || []).map((code) => String(code).toUpperCase()));
        const boroughSet = new Set((boroughs || []).map((name) => String(name).toLowerCase()));
        const lsoa = [];
        const borough = [];
        const found = new Set();
        (features || []).forEach((feature) => {
            const properties = feature.properties || {};
            const code = properties.code ? String(properties.code).toUpperCase() : null;
            if (code && codes.has(code)) {
                lsoa.push(feature);
                found.add(code);
            } else if (properties.borough && boroughSet.has(String(properties.borough).toLowerCase())) {
                borough.push(feature);
            }
        });
        const missingCodes = [...codes].filter((code) => !found.has(code));
        return { lsoa, borough, missingCodes };
    }

    function extendBounds(bounds, coordinates) {
        if (typeof coordinates[0] === "number") {
            bounds.extend({ lat: coordinates[1], lng: coordinates[0] });
            return;
        }
        coordinates.forEach((child) => extendBounds(bounds, child));
    }

    /**
     * 지도에 강조 레이어를 붙인다. map.html이 주제도 GeoJSON을 읽은 뒤 부른다.
     * 반환된 객체: show({ lsoaCodes, boroughs, fit }) → { lsoaCount, boroughFeatureCount, missingCodes }, clear(), setVisible(bool)
     */
    function attach(map, geojson) {
        const layer = new google.maps.Data({ map });
        layer.setStyle((feature) => (feature.getProperty("agentKind") === "lsoa" ? LSOA_STYLE : BOROUGH_STYLE));
        const features = geojson.features || [];
        let visible = true;

        function clear() {
            layer.forEach((feature) => layer.remove(feature));
        }

        function show({ lsoaCodes = [], boroughs = [], fit = true } = {}) {
            clear();
            const picked = pickFeatures(features, lsoaCodes, boroughs);
            const tagged = [
                ...picked.borough.map((feature) => ({ ...feature, properties: { ...feature.properties, agentKind: "borough" } })),
                ...picked.lsoa.map((feature) => ({ ...feature, properties: { ...feature.properties, agentKind: "lsoa" } }))
            ];
            if (tagged.length) layer.addGeoJson({ type: "FeatureCollection", features: tagged });
            const focus = picked.lsoa.length ? picked.lsoa : picked.borough;
            if (fit && focus.length && visible) {
                const bounds = new google.maps.LatLngBounds();
                focus.forEach((feature) => extendBounds(bounds, feature.geometry.coordinates));
                if (!bounds.isEmpty()) map.fitBounds(bounds, 48);
            }
            return { lsoaCount: picked.lsoa.length, boroughFeatureCount: picked.borough.length, missingCodes: picked.missingCodes };
        }

        function setVisible(next) {
            visible = next;
            layer.setMap(next ? map : null);
        }

        return { show, clear, setVisible };
    }

    const api = { pickFeatures, attach };
    if (typeof window !== "undefined") window.AgentChatHighlight = api;
    if (typeof module !== "undefined" && module.exports) module.exports = api;
})();
