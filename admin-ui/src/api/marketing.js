import request from '@/utils/request'

export default {
  listCoupons: (params) => request.get('/api/admin/coupons', { params }),
  createCoupon: (data) => request.post('/api/admin/coupons', data),
  updateCouponStatus: (id, status) => request.put(`/api/admin/coupons/${id}/status`, null, { params: { status } }),

  listSeckill: (params) => request.get('/api/admin/seckill', { params }),
  createSeckill: (data) => request.post('/api/admin/seckill', data),
  updateSeckillStatus: (id, status) => request.put(`/api/admin/seckill/${id}/status`, null, { params: { status } }),
  addSeckillStock: (id, delta) => request.post(`/api/admin/seckill/${id}/add-stock`, null, { params: { delta } })
}
