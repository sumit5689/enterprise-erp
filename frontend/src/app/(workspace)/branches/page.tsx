import { EntityManager } from "@/components/entity-manager";
export default function BranchesPage(){return <EntityManager title="Branches" description="Organize your company locations and assign a unique branch code to each location." endpoint="/api/v1/branches" canDelete fields={[
{name:"companyId",label:"Company ID",required:true,placeholder:"Paste company UUID"},{name:"name",label:"Branch name",required:true},{name:"code",label:"Branch code",required:true,placeholder:"DEL-01"}
]} columns={[{key:"name",label:"Branch"},{key:"code",label:"Code"},{key:"companyName",label:"Company"},{key:"createdAt",label:"Created"}]}/>;}
