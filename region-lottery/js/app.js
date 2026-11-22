/* 省市区抽签：ECharts 中国地图 + 三级钻取 + 多选 + 随机抽签 */
(function () {
    'use strict';

    var DATAV_BASE = 'https://geo.datav.aliyun.com/areas_v3/bound/';
    var ROOT = { adcode: 100000, name: '全国' };
    var LEVEL_TEXT = { province: '省级', city: '市级', district: '区县级' };

    var chart = echarts.init(document.getElementById('map'));
    var geoCache = new Map();          // adcode -> GeoJSON
    var stack = [ROOT];                // 面包屑层级栈
    var currentGeo = null;
    var selected = new Map();          // adcode -> {adcode,name,level,path}
    var clickTimer = null;             // 区分单击/双击

    var winnerAdcode = null;
    var drawingAdcode = null;
    var spinTimer = null;
    var spinStart = 0;
    var spinDuration = 0;
    var spinLastAdcode = null;

    var $ = function (id) { return document.getElementById(id); };
    var breadcrumbEl = $('breadcrumb'), listEl = $('selectedList'),
        countEl = $('selectedCount'), clearBtn = $('clearBtn'),
        drawBtn = $('drawBtn'), mapTip = $('mapTip'),
        modalMask = $('modalMask'), modal = modalMask.querySelector('.modal'),
        modalState = $('modalState'), modalName = $('modalName'),
        modalPath = $('modalPath');

    /* ---------------- 地图数据加载 ---------------- */

    function loadGeo(adcode) {
        if (geoCache.has(adcode)) return Promise.resolve(geoCache.get(adcode));
        var url = (adcode === 100000)
            ? 'data/100000_full.json'
            : DATAV_BASE + adcode + '_full.json';
        return fetch(url).then(function (res) {
            if (!res.ok) throw new Error('HTTP ' + res.status);
            return res.json();
        }).then(function (geo) {
            geoCache.set(adcode, geo);
            return geo;
        });
    }

    function showLevel(adcode) {
        chart.showLoading('default', {
            text: '地图加载中…', color: '#2563eb', textColor: '#6b7280',
            maskColor: 'rgba(255,255,255,0.75)'
        });
        return loadGeo(adcode).then(function (geo) {
            currentGeo = geo;
            var mapName = 'map_' + adcode;
            if (!echarts.getMap(mapName)) echarts.registerMap(mapName, geo);
            renderBreadcrumb();
            renderMap();
            renderTip();
        }).catch(function (err) {
            alert('地图数据加载失败：' + err.message + '\n（省/市边界数据来自阿里云 DataV，需要联网）');
        }).then(function () {
            chart.hideLoading();
            chart.resize();
        });
    }

    function drill(feature) {
        var p = feature.properties;
        if (!p.childrenNum || p.childrenNum <= 0) {
            flashTip('「' + p.name + '」已是最末级行政区');
            return;
        }
        stack.push({ adcode: p.adcode, name: p.name });
        showLevel(p.adcode);
    }

    function backTo(index) {
        if (index >= stack.length - 1) return;
        stack = stack.slice(0, index + 1);
        showLevel(stack[stack.length - 1].adcode);
    }

    /* ---------------- 渲染 ---------------- */

    function featureByName(name) {
        if (!currentGeo) return null;
        for (var i = 0; i < currentGeo.features.length; i++) {
            if (currentGeo.features[i].properties.name === name) return currentGeo.features[i];
        }
        return null;
    }

    function renderMap() {
        var adcode = stack[stack.length - 1].adcode;
        // 用 visualMap 按 value 上色：未选=0 浅蓝，已选=1 金色
        // （本 ECharts 版本 regions/data 的逐项 itemStyle 不生效，visualMap 可靠）
        var data = currentGeo.features.map(function (f) {
            return {
                name: f.properties.name,
                value: selected.has(f.properties.adcode) ? 1 : 0
            };
        });

        chart.setOption({
            tooltip: {
                trigger: 'item',
                formatter: function (p) {
                    var f = featureByName(p.name);
                    var tag = (f && selected.has(f.properties.adcode)) ? '　✅ 已选' : '';
                    return p.name + tag;
                }
            },
            visualMap: {
                show: false,
                type: 'continuous',
                min: 0,
                max: 1,
                inRange: { color: ['#dbeafe', '#f59e0b'] },
                outOfRange: { color: '#dbeafe' }
            },
            series: [{
                type: 'map',
                map: 'map_' + adcode,
                roam: true,
                selectedMode: false,
                scaleLimit: { min: 0.8, max: 8 },
                label: { show: false, fontSize: 11 },
                itemStyle: { areaColor: '#dbeafe', borderColor: '#ffffff', borderWidth: 1 },
                emphasis: {
                    label: { show: true, color: '#7c2d12', fontWeight: 'bold' },
                    itemStyle: { borderColor: '#b45309', borderWidth: 1.4 }
                },
                data: data
            }]
        }, true);
    }

    function renderBreadcrumb() {
        breadcrumbEl.innerHTML = '';
        stack.forEach(function (seg, i) {
            var btn = document.createElement('button');
            btn.className = 'crumb' + (i === stack.length - 1 ? ' current' : '');
            btn.textContent = seg.name;
            if (i < stack.length - 1) {
                btn.onclick = function () { backTo(i); };
            }
            breadcrumbEl.appendChild(btn);
            if (i < stack.length - 1) {
                var sep = document.createElement('span');
                sep.className = 'crumb-sep';
                sep.textContent = '/';
                breadcrumbEl.appendChild(sep);
            }
        });
    }

    function renderTip() {
        var depth = stack.length - 1;
        var msg;
        if (depth === 0) {
            msg = '当前：全国 · 单击选中省份，双击进入该省的市';
        } else if (depth === 1) {
            msg = '当前：' + stack[1].name + ' · 单击选中市，双击进入区/县';
        } else {
            msg = '当前：' + stack[1].name + ' / ' + stack[2].name + ' · 单击选中区/县（最末级）';
        }
        mapTip.textContent = msg;
    }

    var tipTimer = null;
    function flashTip(text) {
        var old = mapTip.textContent;
        mapTip.textContent = text;
        mapTip.style.color = '#d97706';
        clearTimeout(tipTimer);
        tipTimer = setTimeout(function () {
            mapTip.style.color = '';
            renderTip();
        }, 1800);
    }

    /* ---------------- 选择 ---------------- */

    function buildPath(leafName) {
        var parts = stack.slice(1).map(function (s) { return s.name; });
        parts.push(leafName);
        return parts.join(' / ');
    }

    function toggleSelect(feature) {
        var p = feature.properties;
        if (selected.has(p.adcode)) {
            selected.delete(p.adcode);
        } else {
            selected.set(p.adcode, {
                adcode: p.adcode,
                name: p.name,
                level: p.level,
                path: buildPath(p.name)
            });
        }
        refresh();
    }

    function refresh() {
        renderMap();
        renderList();
    }

    function renderList() {
        listEl.innerHTML = '';
        var items = Array.from(selected.values());
        countEl.textContent = items.length;
        clearBtn.disabled = items.length === 0;
        drawBtn.disabled = items.length === 0;

        if (items.length === 0) {
            var empty = document.createElement('li');
            empty.className = 'empty';
            empty.innerHTML = '还没有候选地区<br>在地图上单击选择，可跨省/市/区混选';
            listEl.appendChild(empty);
            return;
        }

        items.forEach(function (it) {
            var li = document.createElement('li');
            li.className = 'chip';
            if (it.adcode === winnerAdcode) li.classList.add('winner');
            if (it.adcode === drawingAdcode) li.classList.add('drawing');
            li.dataset.adcode = String(it.adcode);

            var tag = document.createElement('span');
            tag.className = 'chip-level';
            tag.textContent = LEVEL_TEXT[it.level] || '地区';

            var path = document.createElement('span');
            path.className = 'chip-path';
            path.textContent = it.path;

            var del = document.createElement('button');
            del.className = 'chip-del';
            del.textContent = '×';
            del.title = '移除';
            del.onclick = function () {
                selected.delete(it.adcode);
                if (winnerAdcode === it.adcode) winnerAdcode = null;
                refresh();
            };

            li.appendChild(tag);
            li.appendChild(path);
            li.appendChild(del);
            listEl.appendChild(li);
        });
    }

    /* ---------------- 抽签 ---------------- */

    function openModal() {
        modalMask.classList.add('show');
        modal.classList.remove('win');
    }
    function closeModal() {
        modalMask.classList.remove('show');
        modal.classList.remove('win');
        stopSpin();
    }

    function stopSpin() {
        clearTimeout(spinTimer);
        spinTimer = null;
        drawingAdcode = null;
    }

    function startDraw() {
        var items = Array.from(selected.values());
        if (items.length === 0) return;
        stopSpin();
        winnerAdcode = null;
        modal.classList.remove('win');
        modalState.textContent = '抽签中…';
        modalPath.textContent = '';
        openModal();

        spinStart = Date.now();
        spinDuration = items.length === 1 ? 500 : 2200 + Math.random() * 1100;
        spinLastAdcode = null;
        spin(items);
    }

    function spin(items) {
        var elapsed = Date.now() - spinStart;
        var pick;
        do {
            pick = items[Math.floor(Math.random() * items.length)];
        } while (items.length > 1 && pick.adcode === spinLastAdcode);
        spinLastAdcode = pick.adcode;

        drawingAdcode = pick.adcode;
        modalName.textContent = pick.name;
        renderList();
        var li = listEl.querySelector('.chip[data-adcode="' + pick.adcode + '"]');
        if (li) li.scrollIntoView({ block: 'nearest' });

        if (elapsed >= spinDuration) {
            finishDraw(pick);
            return;
        }
        // 越接近结束滚动越慢（缓出效果）
        var t = elapsed / spinDuration;
        var delay = 55 + 260 * t * t;
        spinTimer = setTimeout(function () { spin(items); }, delay);
    }

    function finishDraw(item) {
        stopSpin();
        winnerAdcode = item.adcode;
        modal.classList.add('win');
        modalState.textContent = '🎉 抽中了';
        modalName.textContent = item.name;
        modalPath.textContent = item.path;
        renderList();
        var li = listEl.querySelector('.chip[data-adcode="' + item.adcode + '"]');
        if (li) li.scrollIntoView({ block: 'nearest' });
    }

    /* ---------------- 事件绑定 ---------------- */

    chart.on('click', function (params) {
        if (params.componentType !== 'series') return;
        var f = featureByName(params.name);
        if (!f) return;
        clearTimeout(clickTimer);
        clickTimer = setTimeout(function () {
            clickTimer = null;
            toggleSelect(f);
        }, 260);
    });

    chart.on('dblclick', function (params) {
        if (params.componentType !== 'series') return;
        var f = featureByName(params.name);
        if (!f) return;
        clearTimeout(clickTimer);
        clickTimer = null;
        drill(f);
    });

    clearBtn.onclick = function () {
        if (selected.size === 0) return;
        if (!confirm('确定清空全部 ' + selected.size + ' 个候选地区？')) return;
        selected.clear();
        winnerAdcode = null;
        refresh();
    };
    drawBtn.onclick = startDraw;
    $('redrawBtn').onclick = startDraw;
    $('closeModalBtn').onclick = closeModal;
    modalMask.addEventListener('click', function (e) {
        if (e.target === modalMask) closeModal();
    });
    document.addEventListener('keydown', function (e) {
        if (e.key === 'Escape') closeModal();
    });

    window.addEventListener('resize', function () { chart.resize(); });

    /* ---------------- 启动 ---------------- */
    showLevel(ROOT.adcode);
})();
