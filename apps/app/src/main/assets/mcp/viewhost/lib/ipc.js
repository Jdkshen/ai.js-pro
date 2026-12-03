/* Embedded compatibility facade. Only the scoped client starts or controls the owned service. */
var client=require('../client.js');
function ensure(){var result=client.control({action:'start',assetVersion:'v1'});return result.ok===true;}
function ask(op,fields,ms){
 var state=client.control({action:'state'}), session=state.ok&&state.data?state.data.sessionId:null;
 var result=client.control({action:op==='exit'?'close':op,sessionId:session,params:fields||{},timeoutMs:ms||15000});
 return result.ok?result.data:{__err:result.error.message,code:result.error.code};
}
module.exports={ensure:ensure,ask:ask};
