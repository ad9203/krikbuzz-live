package krikbuzz_backend.dto;

public record CreateBallRequest(

    Integer innings,

    Integer overNumber,

    Integer batterRuns,

    Integer extraRuns,

    Boolean wicket,

    Boolean legalDelivery,

    String extraType,

    String commentary

) {}