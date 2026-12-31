import * as echarts from 'echarts/core'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import { GraphicComponent, GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { getStatusMeta } from '../../../shared/constants/status'
import { scaleChartFonts } from '../utils/scaleChartFonts'

echarts.use([BarChart, LineChart, PieChart, GraphicComponent, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])
const chartStyle = {
  textStyle: { fontFamily: '-apple-system, BlinkMacSystemFont, Segoe UI, Microsoft YaHei, sans-serif', color: '#8390a4' },
  animationDuration: 300,
  tooltip: { trigger: 'axis', renderMode: 'richText', backgroundColor: '#1f304d', borderWidth: 0, padding: [10, 12], textStyle: { color: '#e5edf8', fontSize: 11 } },
  grid: { top: 24, left: 16, right: 20, bottom: 20, containLabel: true }
}
function categoryAxis(labels) { return { type: 'category', data: labels, axisLine: { lineStyle: { color: '#e9edf4' } }, axisTick: { show: false }, axisLabel: { color: '#8c99ad', fontSize: 10, interval: 'auto', hideOverlap: true } } }
function valueAxis(name) { return { type: 'value', name, nameTextStyle: { color: '#9ba7ba', fontSize: 9 }, splitLine: { lineStyle: { color: '#eff2f7', type: 'dashed' } }, axisLabel: { color: '#96a3b6', fontSize: 10 }, minInterval: name === 'GB' ? undefined : 1 } }
// 把排名数据转成横向柱状图，并保留每项的列表钻取条件。
function renderRanking(chart, rows, color, label = row => row.name) {
  if (!chart) return
  const data = [...rows].reverse()
  updateChart(chart, { ...chartStyle, grid: { top: 12, left: 15, right: 32, bottom: 14, containLabel: true }, xAxis: { ...valueAxis(), splitNumber: 3 }, yAxis: { ...categoryAxis(data.map(label)), inverse: false, axisLabel: { fontSize: 10, color: '#7f8fa7', width: 110, overflow: 'truncate' }, axisLine: { show: false } }, series: [{ type: 'bar', barMaxWidth: 13, data: data.map(row => ({ value: row.value, name: label(row), filter: row.filter })), itemStyle: { color, borderRadius: [0, 4, 4, 0] }, label: { show: true, position: 'right', fontSize: 9, color: '#94a2b6' } }] })
}
// 归位状态使用与状态徽标一致的低饱和色，避免与主统计的颜色冲突。
const placementColors = { SYNCED: '#57b9c9', WAITING: '#7294df', WAITING_IMPORT: '#6790e6', WAITING_KOMGA: '#8b7cdb', WAITING_REVIEW: '#e8b34d', RUNNING: '#9a87d7', RETRY: '#c9a86a', FAILED: '#d9776f', CONFLICT: '#d15f6b', CANCELLED: '#b7c0cf', SKIPPED_EXISTING: '#9fb3c8', SKIPPED_IGNORED: '#b0b8c4' }
function placementColor(status) { return placementColors[status] || '#8b9bb4' }
// 先按系统字号调整文字，再替换图表配置，避免切换字号后残留旧样式。
function updateChart(chart, option) { chart?.setOption(scaleChartFonts(option), true) }

// 图表与当前页面实例绑定，卸载时同步释放尺寸监听器和全部图表。
export function useDashboardCharts({
  trendMetric, timeline, statusRows, total, contentRows, dimension, collectionRows, languageRows, queryRows,
  rssMetric, rssDaily, rssFunnel, rssPlacement, languageLabel, formatCount
}) {
  const charts = new Map()
  let resizeObserver
  let disposed = false

  function mountCharts(elements, openGalleries) {
    resizeObserver = new ResizeObserver(resizeCharts)
    Object.entries(elements).forEach(([key, element]) => {
      const chart = echarts.init(element.value)
      chart.on('click', event => { if (event.data?.filter && Object.keys(event.data.filter).length) openGalleries(event.data.filter) })
      charts.set(key, chart)
      resizeObserver.observe(element.value)
    })
  }

  function disposeCharts() {
    disposed = true
    resizeObserver?.disconnect()
    charts.forEach(chart => chart.dispose())
  }

  // 按归位状态绘制横向柱状图，颜色区分成功、等待与异常，标签直接显示数量。
  function renderPlacement(chart) {
    if (!chart) return
    const data = [...rssPlacement.value].reverse()
    updateChart(chart, { ...chartStyle, grid: { top: 12, left: 15, right: 36, bottom: 14, containLabel: true }, xAxis: { ...valueAxis(), splitNumber: 3 }, yAxis: { ...categoryAxis(data.map(row => row.name)), inverse: false, axisLine: { show: false }, axisLabel: { fontSize: 10, color: '#7f8fa7', width: 110, overflow: 'truncate' } }, series: [{ type: 'bar', barMaxWidth: 13, data: data.map(row => ({ value: row.value, name: row.name, itemStyle: { color: placementColor(row.status), borderRadius: [0, 4, 4, 0] } })), label: { show: true, position: 'right', fontSize: 9, color: '#94a2b6' } }] })
  }
  // RSS 面板在漏斗与近两周趋势间切换，两种视图共用同一块图表区域。
  function renderRssPanel(chart) {
    if (!chart) return
    if (rssMetric.value === 'trend') {
      const daily = rssDaily.value
      updateChart(chart, { ...chartStyle, grid: { top: 20, left: 16, right: 20, bottom: 34, containLabel: true }, legend: { bottom: 0, itemWidth: 8, itemHeight: 8, icon: 'circle', textStyle: { color: '#8c99ac', fontSize: 10 } }, xAxis: { ...categoryAxis(daily.map(row => String(row.date).slice(5))), boundaryGap: false }, yAxis: valueAxis('数量'), series: [
        { name: '发现', type: 'line', smooth: .2, symbol: 'circle', symbolSize: 4, lineStyle: { width: 2 }, itemStyle: { color: '#5276e8' }, data: daily.map(row => Number(row.discovered || 0)) },
        { name: '满足条件', type: 'line', smooth: .2, symbol: 'circle', symbolSize: 4, lineStyle: { width: 2 }, itemStyle: { color: '#57b9c9' }, data: daily.map(row => Number(row.eligible || 0)) },
        { name: '已归合集', type: 'line', smooth: .2, symbol: 'circle', symbolSize: 4, lineStyle: { width: 2 }, itemStyle: { color: '#8b7cdb' }, data: daily.map(row => Number(row.placed || 0)) }] })
      return
    }
    renderRanking(chart, rssFunnel.value, '#6790e6')
  }
  // 根据当前指标和统计结果重建各图表，统一保留筛选条件与点击入口。
  function renderCharts() {
    if (disposed) return
    const count = trendMetric.value === 'count'
    updateChart(charts.get('timeline'), { ...chartStyle, grid: { top: 25, left: 17, right: 20, bottom: 24, containLabel: true }, xAxis: { ...categoryAxis(timeline.value.map(row => row.date)), boundaryGap: false }, yAxis: valueAxis(count ? '记录数' : 'GB'), series: [{ type: 'line', smooth: .2, symbol: 'circle', symbolSize: 5, showSymbol: timeline.value.length <= 35, lineStyle: { width: 2.5 }, itemStyle: { color: '#5276e8' }, areaStyle: { color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [{ offset: 0, color: '#6088fa38' }, { offset: 1, color: '#6088fa02' }]) }, data: timeline.value.map(row => ({ value: count ? Number(row.value) : Number((Number(row.size_mb || 0) / 1024).toFixed(2)), filter: row.filter })) }] })
    updateChart(charts.get('status'), { ...chartStyle, tooltip: { ...chartStyle.tooltip, trigger: 'item' }, legend: { type: 'scroll', bottom: 0, itemWidth: 7, itemHeight: 7, icon: 'circle', textStyle: { color: '#8c99ac', fontSize: 10 } }, series: [{ type: 'pie', radius: ['47%', '72%'], center: ['50%', '43%'], label: { show: false }, emphasis: { label: { show: true, fontSize: 11, formatter: '{b}\n{d}%' } }, itemStyle: { borderWidth: 3, borderColor: '#fff', borderRadius: 4 }, data: statusRows.value.map(row => ({ name: getStatusMeta(row.name).label, value: row.value, filter: row.filter || { status: row.name }, itemStyle: { color: getStatusMeta(row.name).color } })) }], graphic: [{ type: 'text', left: 'center', top: '34%', style: { text: formatCount(total.value), fill: '#31415a', fontSize: 26, fontWeight: 600 } }, { type: 'text', left: 'center', top: '46%', style: { text: '范围内记录', fill: '#9da8ba', fontSize: 10 } }] })
    updateChart(charts.get('content'), { ...chartStyle, xAxis: {...categoryAxis(contentRows.value.map(row => row.name)), axisLabel: { fontSize: 10, color: '#8c99ad', interval: 0, hideOverlap: true } }, yAxis: valueAxis('画廊数'), series: [{ type: 'bar', barMaxWidth: 30, data: contentRows.value.map(row => ({ name: row.name, value: row.value, filter: row.filter })), itemStyle: { color: ({ rating: '#e8b34d', pages: '#57b9c9', size: '#8b7cdb', dedupe: '#6790e6' })[dimension.value], borderRadius: [5, 5, 0, 0] }, label: { show: true, position: 'top', color: '#93a1b6', fontSize: 10 } }] })
    renderRanking(charts.get('collections'), collectionRows.value, '#7294df')
    renderRanking(charts.get('languages'), languageRows.value, '#5eb7ba', row => languageLabel(row.name))
    renderRanking(charts.get('queries'), queryRows.value, '#9a87d7')
    renderRssPanel(charts.get('rssFunnel'))
    renderPlacement(charts.get('rssPlacement'))
  }
  function resizeCharts() { if (!disposed) charts.forEach(chart => chart.resize()) }

  return { renderCharts, resizeCharts, mountCharts, disposeCharts }
}
