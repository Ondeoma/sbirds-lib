-- 列がすでにある（移行の変更だけが残り、履歴の行が無い）状態を再現する
alter table pre add column c int;
