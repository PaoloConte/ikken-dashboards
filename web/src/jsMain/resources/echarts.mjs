// Only the parts of ECharts the chart layer uses: ES imports, so that webpack can drop the rest of the library.
import { init, use } from 'echarts/core';
import { BarChart, LineChart, PieChart, SankeyChart, ScatterChart } from 'echarts/charts';
import { GridComponent, TooltipComponent } from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';

use([BarChart, LineChart, PieChart, SankeyChart, ScatterChart, GridComponent, TooltipComponent, CanvasRenderer]);

export { init };
