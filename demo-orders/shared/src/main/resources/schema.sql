create sequence if not exists order_seq start with 1000;

create table if not exists orders (
    id          bigint       primary key,
    customer_id bigint       not null,
    sku         varchar(64)  not null,
    quantity    int          not null,
    amount      bigint       not null,
    status      varchar(16)  not null
);

create table if not exists outbox (
    id          bigint        auto_increment primary key,
    topic       varchar(128)  not null,
    msg_key     varchar(64),
    payload     varchar(4000) not null,
    traceparent varchar(128),
    sent        boolean       not null
);
