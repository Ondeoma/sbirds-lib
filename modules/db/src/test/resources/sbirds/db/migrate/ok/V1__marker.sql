-- 移行の SQL と flyway_schema_history の行が同じトランザクションでコミットされるかを、行の xmin で確かめる
create table marker (id int primary key);
insert into marker values (1);
