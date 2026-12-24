-- 初始化开发测试所需的部门数据，供非生产环境的测试账号按部门名称关联。
-- 依赖 sys_dept.name 的唯一约束跳过已存在记录，确保迁移重复执行时不会插入重复部门或报错。
INSERT INTO sys_dept (name) VALUES ('研发部'), ('产品部') ON CONFLICT (name) DO NOTHING;
