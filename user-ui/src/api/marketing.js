import request from '@/utils/request'

export default {
  listCouponTemplates: () => request.get('/api/coupons/templates'),
  claimCoupon: (templateId) => request.post(`/api/coupons/${templateId}/claim`),
  listMyCoupons: (status) => request.get('/api/coupons/mine', { params: status ? { status } : undefined }),

  listSeckillActivities: () => request.get('/api/seckill/activities'),
  placeSeckillOrder: (activityId, data) => request.post(`/api/seckill/${activityId}/order`, data),
  getSeckillOrderResult: (requestId) => request.get(`/api/seckill/order-result/${requestId}`)
}
