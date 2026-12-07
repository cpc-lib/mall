import request from '@/utils/request'

export default {
  overview: (params) => request.get('/api/admin/order/stats/overview', { params }),
  products: (params) => request.get('/api/admin/order/stats/products', { params }),
  refreshDaily: (statDate) => request.post('/api/admin/order/stats/refresh-daily', null, { params: statDate ? { statDate } : undefined })
}
