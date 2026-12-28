/* Embedded compatibility facade. Only the scoped client starts or controls the owned service. */
var client=require('../client.js');
function ensure(){var result=client.control({action:'start',assetVersion:'v1'});return result.ok===true;}
function failure(reply){
 var error=reply.error||{};
 return {__err:error.message||'ViewHost outcome unknown',code:error.code||'UNKNOWN_OUTCOME',
  requestId:reply.requestId,sessionId:reply.sessionId,generation:reply.generation,targetId:reply.targetId,
  unknownOutcome:!!reply.unknownOutcome,retrySameArguments:reply.retrySameArguments};
}
function ask(op,fields,ms){
 var state=client.control({action:'state'});
 if(!state.ok)return failure(state);
 if(op==='state')return state.data;
 if(!state.data||!state.data.active||!state.data.sessionId)
  return {__err:'ViewHost is inactive',code:'SERVICE_NOT_RUNNING',unknownOutcome:!!(state.data&&state.data.unknownOutcome)};
 var result=client.control({action:op==='exit'?'close':op,sessionId:state.data.sessionId,
  generation:state.data.generation,params:fields||{},timeoutMs:ms||15000});
 return result.ok?result.data:failure(result);
}
module.exports={ensure:ensure,ask:ask};
